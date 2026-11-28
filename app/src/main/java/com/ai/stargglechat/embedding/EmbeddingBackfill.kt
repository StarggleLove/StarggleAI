package com.ai.stargglechat.embedding

import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/**
 * 向量重建的存储薄接口：EmbeddingBackfill 只依赖本抽象，
 * JVM 单测注入假实现，不依赖 Room。
 */
interface VectorBackfillStore {

    /** 按 keyset 游标分批取已带向量的 RAG 片段（chunk_id 升序；afterId = 上一批末行主键，首批传空串）*/
    suspend fun ragBatch(limit: Int, afterId: String): List<RagChunkBackfillRow>

    /** 原位覆写向量；value 为 null 表示重建失败置空（退出后续扫描与召回）*/
    suspend fun updateRagVectors(updates: List<Pair<String, String?>>)

    /** 按 keyset 游标分批取已带向量的房间对话（room_history_id 升序；首批传 0）*/
    suspend fun roomDialogueBatch(limit: Int, afterId: Int): List<RoomDialogueBackfillRow>

    suspend fun updateRoomDialogueVectors(updates: List<Pair<Int, String?>>)

    /** 按 keyset 游标分批取已带向量的单聊对话（history_id 升序；首批传空串）*/
    suspend fun userDialogueBatch(limit: Int, afterId: String): List<UserDialogueBackfillRow>

    suspend fun updateUserDialogueVectors(updates: List<Pair<String, String?>>)

    /** 清空情绪模板向量（旧模型数据；情绪比对链路当前处于停用状态）*/
    suspend fun deleteAllEmotionVectors()
}

/** RAG 索引片段的重建所需字段 */
data class RagChunkBackfillRow(
    val chunkId: String,
    val chunkType: String,
    val chunkText: String
)

/** 房间对话的重建所需字段（summaryContent 在库，可完整还原嵌入输入）*/
data class RoomDialogueBackfillRow(
    val roomHistoryId: Int,
    val userDialogue: String?,
    val systemDialogue: String?,
    val summaryContent: String?
)

/** 单聊对话的重建所需字段（旧 DeepSeek 摘要不曾入库，按既有回退规则截 150 字）*/
data class UserDialogueBackfillRow(
    val historyId: String,
    val userDialogue: String?,
    val systemDialogue: String?
)

/**
 * embedding 模型版本标记（存于 app_meta，随全量备份往返）。
 *
 * 值含模型名与维度：换模型或改维度时更新 META_VALUE 即可再次触发全量重建。
 */
object EmbeddingModelMarker {
    const val META_KEY = "embedding_model_version"
    const val META_VALUE = "embeddinggemma-2-text-270m:768"
}

/**
 * 一次性语义向量重建。
 *
 * 背景：EmbeddingGemma-300M → EmbeddingGemma-2-Text-270M 换代后新旧向量空间不兼容，
 * 旧 768 维向量会通过消费端的维度校验但余弦分数完全错乱，必须显式重建。
 *
 * 触发条件：app_meta.embedding_model_version != [EmbeddingModelMarker.META_VALUE]
 * （升级安装 / 恢复旧备份后标记缺失或过期；恢复新备份则标记随备份回来，不误触发）。
 *
 * 幂等性：每行原地覆写；进程中途被杀则标记未写，下次启动整趟重跑。
 * 失败语义：单行嵌入失败或输出全零 → 该行向量置空（消费端按无向量跳过，杜绝脏分数），
 * 该行也不再被后续重建批查询选中。
 *
 * 嵌入输入规则逐字镜像各原始写入方：
 * - room_rag_index：npc_memory 加 "npc_memory: " 前缀，统一截 256（RoomAdventureService/AdventureAgentService 写入规则）
 * - room_dialogue_history："用户：X。角色：Y"（summary 优先），截 300（saveDialogueEmbedding 规则）
 * - user_dialogue_history："用户：X。角色：Y" 截 150（DeepSeek 摘要不可重建，走既有截断回退）
 */
class EmbeddingBackfill(
    private val store: VectorBackfillStore,
    private val embedder: TextEmbedder,
    private val meta: com.ai.stargglechat.data.local.dao.AppMetaDao,
    private val batchSize: Int = BATCH_SIZE,
    private val batchDelayMs: Long = BATCH_DELAY_MS
) {

    companion object {
        private const val TAG = "EmbeddingBackfill"
        private const val BATCH_SIZE = 32
        private const val BATCH_DELAY_MS = 20L
        private const val LOG_EVERY_ROWS = 100
        private const val CHUNK_TYPE_NPC_MEMORY = "npc_memory"
        private const val RAG_TEXT_MAX = 256
        private const val ROOM_DIALOGUE_MAX = 300
        private const val USER_DIALOGUE_MAX = 150
    }

    /**
     * 检查标记并执行重建。
     * @return true 表示执行了重建并写入新标记；false 表示标记已一致（无需重建）
     */
    suspend fun runIfNeeded(): Boolean = withContext(Dispatchers.Default) {
        if (meta.get(EmbeddingModelMarker.META_KEY) == EmbeddingModelMarker.META_VALUE) {
            return@withContext false
        }
        Log.i(TAG, "检测到向量模型版本变更，开始一次性重建（模型=${EmbeddingModelMarker.META_VALUE}）")

        reembedRagIndex()
        reembedRoomDialogueHistory()
        reembedUserDialogueHistory()
        store.deleteAllEmotionVectors()

        // 标记最后写：中途崩溃/取消则标记缺失，下次启动整趟重跑（逐行覆写幂等）
        meta.put(EmbeddingModelMarker.META_KEY, EmbeddingModelMarker.META_VALUE)
        Log.i(TAG, "向量重建完成，标记已写入")
        true
    }

    private suspend fun reembedRagIndex() {
        var afterId = ""
        var processed = 0
        var failed = 0
        while (true) {
            currentCoroutineContext().ensureActive()
            val batch = store.ragBatch(batchSize, afterId)
            if (batch.isEmpty()) break
            val updates = batch.map { row ->
                val text = if (row.chunkType == CHUNK_TYPE_NPC_MEMORY) {
                    "npc_memory: " + row.chunkText.take(RAG_TEXT_MAX)
                } else {
                    row.chunkText.take(RAG_TEXT_MAX)
                }
                row.chunkId to reembedOrNull(text)
            }
            store.updateRagVectors(updates)
            processed += batch.size
            failed += updates.count { it.second == null }
            // 游标推进到本批末行主键：失败置空的行退出候选集也不影响后续批次
            // （OFFSET 分页会因候选集左移而跳过未处理的旧行）
            afterId = batch.last().chunkId
            logProgress("room_rag_index", processed, failed)
            delay(batchDelayMs)
        }
        Log.i(TAG, "room_rag_index 重建完成: 处理=$processed, 失败置空=$failed")
    }

    private suspend fun reembedRoomDialogueHistory() {
        var afterId = 0
        var processed = 0
        var failed = 0
        while (true) {
            currentCoroutineContext().ensureActive()
            val batch = store.roomDialogueBatch(batchSize, afterId)
            if (batch.isEmpty()) break
            val updates = batch.map { row ->
                val systemText = row.summaryContent?.takeIf { it.isNotBlank() } ?: row.systemDialogue ?: ""
                val combined = "用户：${row.userDialogue ?: ""}。角色：$systemText"
                val text = if (combined.length > ROOM_DIALOGUE_MAX) combined.take(ROOM_DIALOGUE_MAX) else combined
                row.roomHistoryId to reembedOrNull(text)
            }
            store.updateRoomDialogueVectors(updates)
            processed += batch.size
            failed += updates.count { it.second == null }
            // 同上：keyset 游标不受失败置空影响，不漏行
            afterId = batch.last().roomHistoryId
            logProgress("room_dialogue_history", processed, failed)
            delay(batchDelayMs)
        }
        Log.i(TAG, "room_dialogue_history 重建完成: 处理=$processed, 失败置空=$failed")
    }

    private suspend fun reembedUserDialogueHistory() {
        var afterId = ""
        var processed = 0
        var failed = 0
        while (true) {
            currentCoroutineContext().ensureActive()
            val batch = store.userDialogueBatch(batchSize, afterId)
            if (batch.isEmpty()) break
            val updates = batch.map { row ->
                val combined = "用户：${row.userDialogue ?: ""}。角色：${row.systemDialogue ?: ""}"
                // DeepSeek 摘要不曾入库、不可重建——沿用写入方的截断回退规则
                val text = if (combined.length > USER_DIALOGUE_MAX) combined.take(USER_DIALOGUE_MAX) else combined
                row.historyId to reembedOrNull(text)
            }
            store.updateUserDialogueVectors(updates)
            processed += batch.size
            failed += updates.count { it.second == null }
            // 同上：keyset 游标不受失败置空影响，不漏行
            afterId = batch.last().historyId
            logProgress("user_dialogue_history", processed, failed)
            delay(batchDelayMs)
        }
        Log.i(TAG, "user_dialogue_history 重建完成: 处理=$processed, 失败置空=$failed")
    }

    /**
     * 单行重建：成功返回向量串；
     * 失败（异常 / 维度不符 / 全零向量）返回 null，由调用方置空该行旧向量。
     * 引擎级不可用（[EmbeddingUnavailableException]）上抛中止整趟：
     * 保留未处理行的旧向量且不写版本标记，下次启动重跑——避免整表被逐批清空后假装成功。
     */
    private suspend fun reembedOrNull(text: String): String? {
        val vector = try {
            embedder.embedDocument(text)
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: EmbeddingUnavailableException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "重建嵌入失败: ${e.message}")
            return null
        }
        if (vector.size != EmbeddingService.EMBEDDING_DIM || vector.all { it == 0f }) {
            return null
        }
        return VectorCodec.encode(vector)
    }

    private fun logProgress(table: String, processed: Int, failed: Int) {
        if (processed % LOG_EVERY_ROWS < batchSize) {
            Log.i(TAG, "$table 重建进度: $processed 行（失败置空 $failed）")
        }
    }
}
