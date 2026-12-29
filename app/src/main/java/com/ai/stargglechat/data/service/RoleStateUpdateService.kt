// data/service/RoleStateUpdateService.kt
package com.ai.stargglechat.data.service

import androidx.room.RoomDatabase
import androidx.room.withTransaction
import com.ai.stargglechat.config.AppLogger
import com.ai.stargglechat.data.local.entity.MemoryChangeLogEntity
import com.ai.stargglechat.data.local.entity.RoleCardEntity
import com.ai.stargglechat.data.local.entity.RoleLiveStateEntity
import com.ai.stargglechat.data.local.entity.UserDialogueHistoryEntity
import com.ai.stargglechat.data.repository.MemoryChangeLogRepository
import com.ai.stargglechat.data.repository.RoleCardRepository
import com.ai.stargglechat.data.repository.RoleLiveStateRepository
import com.ai.stargglechat.data.repository.UserDialogueHistoryRepository
import com.ai.stargglechat.data.util.MemorySourceHash
import com.ai.stargglechat.data.util.RoleStateSchema
import com.ai.stargglechat.network.llm.LlmConfigResolver
import com.ai.stargglechat.network.service.DeepSeekService
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * 角色实时状态（role_live_state）更新任务。
 *
 * 每轮回复落库后由 ChatStreamService 异步触发：把「当前状态 + 本轮对话原文」交给 LLM，
 * 只输出有剧情证据的变化字段（JSON patch），合并写回当前态并在 memory_change_log 记 ADD/MOD 旧值。
 *
 * 一致性（复用记忆一致性改造的机制）：
 * - 版本戳：任务启动时记录 MemorySourceHash(anchor)，写回前重读 anchor 校验，
 *   源消息被编辑/撤回/重回/切变体则丢弃晚到结果；
 * - 乱序保护：已有状态行的 source_history_id >= 本次 historyId 时跳过
 *   （history_id 为等宽雪花 TEXT，字典序==数值序，与既有 DAO 口径一致）；
 * - 失败/未配置模型/离线/解析失败一律静默（状态表保持为空 → prompt 不注入该段）。
 * 已知限制：切换变体不即时重建状态，下一次更新会以新活跃原文为准修正。
 */
class RoleStateUpdateService(
    private val roleLiveStateRepository: RoleLiveStateRepository,
    private val roleCardRepository: RoleCardRepository,
    private val userDialogueHistoryRepository: UserDialogueHistoryRepository,
    private val memoryChangeLogRepository: MemoryChangeLogRepository,
    private val deepSeekService: DeepSeekService,
    private val llmConfigResolver: LlmConfigResolver,
    private val db: RoomDatabase? = null
) {

    companion object {
        private const val TAG = "RoleStateUpdateService"

        /** 状态 patch 输出很短，压缩输出长度控制成本 */
        private const val MAX_OUTPUT_LENGTH = 500

        /** 单侧对话原文送入 prompt 的最大字符数，避免超长请求 */
        private const val MAX_DIALOGUE_CHARS = 2000
    }

    /** 异步启动一次状态更新（best-effort，不阻塞主流程、不抛出） */
    fun startUpdate(roleId: String, userId: String, sceneId: String, historyId: String) {
        val exceptionHandler = CoroutineExceptionHandler { _, throwable ->
            AppLogger.e(TAG, "状态更新任务未捕获异常: $historyId", throwable)
        }
        CoroutineScope(Dispatchers.IO + SupervisorJob() + exceptionHandler).launch {
            processUpdate(roleId, userId, sceneId, historyId)
        }
    }

    suspend fun processUpdate(roleId: String, userId: String, sceneId: String, historyId: String) {
        try {
            if (roleId.isBlank() || userId.isBlank() || sceneId.isBlank() || historyId.isBlank()) return
            val anchor = userDialogueHistoryRepository.getById(historyId) ?: return
            if (anchor.systemDialogue.isNullOrBlank()) return
            val roleCard = roleCardRepository.getByRoleId(roleId) ?: return
            val sourceHash = MemorySourceHash.of(anchor)

            val existing = roleLiveStateRepository.getByScope(roleId, userId, sceneId)
            val currentFields = if (existing != null) {
                RoleStateSchema.decode(existing.fieldsJson).ifEmpty { RoleStateSchema.initialFields(roleCard) }
            } else {
                RoleStateSchema.initialFields(roleCard)
            }

            // LLM 调用在事务外
            val endpoint = llmConfigResolver.resolveText(userId)
            val response = deepSeekService.getModelResponse(
                systemContent = buildSystemPrompt(),
                userContent = buildUserPrompt(roleCard, currentFields, anchor),
                length = MAX_OUTPUT_LENGTH,
                endpoint = endpoint,
                hisChat = emptyList(),
                chatModel = "0",
                roleName = roleCard.roleName,
                userName = "",
                compulsorySettings = "",
                params = emptyMap()
            )
            if (!response.success || response.content.isNullOrBlank()) {
                AppLogger.d(TAG, "状态更新跳过（模型无有效返回）: historyId=$historyId")
                return
            }
            val cleaned = stripThink(response.content)
            val patch = RoleStateSchema.parsePatch(cleaned)
            if (patch.isEmpty()) {
                AppLogger.d(TAG, "状态无变化，跳过写回: historyId=$historyId")
                return
            }

            runInTransaction {
                // 版本戳校验：源消息在任务期间被编辑/撤回/重回/切变体 → 丢弃晚到结果
                val freshAnchor = userDialogueHistoryRepository.getById(historyId)
                if (freshAnchor == null || MemorySourceHash.of(freshAnchor) != sourceHash) {
                    AppLogger.d(TAG, "晚到状态更新已丢弃（源消息已变更/删除），historyId=$historyId")
                    return@runInTransaction
                }
                val row = roleLiveStateRepository.getByScope(roleId, userId, sceneId)
                // 乱序保护：已有更新的状态来源 → 晚到的旧轮次不覆盖
                if (row?.sourceHistoryId != null && row.sourceHistoryId >= historyId) {
                    AppLogger.d(TAG, "乱序状态更新已跳过，historyId=$historyId <= ${row.sourceHistoryId}")
                    return@runInTransaction
                }

                val baseFields = if (row != null) {
                    RoleStateSchema.decode(row.fieldsJson).ifEmpty { RoleStateSchema.initialFields(roleCard) }
                } else {
                    currentFields
                }
                val newJson = RoleStateSchema.toJson(RoleStateSchema.applyPatch(baseFields, patch))
                val oldJson = row?.fieldsJson
                if (oldJson != null && oldJson == newJson) return@runInTransaction

                val batchId = roleLiveStateRepository.nextId()
                if (row == null) {
                    val stateId = roleLiveStateRepository.nextId()
                    val now = System.currentTimeMillis()
                    roleLiveStateRepository.insert(
                        RoleLiveStateEntity(
                            stateId = stateId,
                            roleId = roleId,
                            userId = userId,
                            sceneId = sceneId,
                            fieldsJson = newJson,
                            batchId = batchId,
                            sourceHistoryId = historyId,
                            createdAt = now,
                            updatedAt = now
                        )
                    )
                    memoryChangeLogRepository.appendChange(
                        tableName = MemoryChangeLogEntity.TABLE_LIVE_STATE,
                        roleId = roleId,
                        userId = userId,
                        sceneId = sceneId,
                        targetId = stateId,
                        op = MemoryChangeLogEntity.OP_ADD,
                        oldValue = null,
                        newValue = newJson,
                        sourceHistoryId = historyId,
                        batchId = batchId
                    )
                } else {
                    roleLiveStateRepository.updateFields(row.stateId, newJson, batchId, historyId)
                    memoryChangeLogRepository.appendChange(
                        tableName = MemoryChangeLogEntity.TABLE_LIVE_STATE,
                        roleId = roleId,
                        userId = userId,
                        sceneId = sceneId,
                        targetId = row.stateId,
                        op = MemoryChangeLogEntity.OP_MOD,
                        oldValue = oldJson,
                        newValue = newJson,
                        sourceHistoryId = historyId,
                        batchId = batchId
                    )
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            AppLogger.e(TAG, "状态更新失败: historyId=$historyId", e)
        }
    }

    private suspend fun <T> runInTransaction(block: suspend () -> T): T =
        if (db != null) db.withTransaction(block) else block()

    private fun buildSystemPrompt(): String = buildString {
        appendLine("你是一个角色实时状态维护助手。根据角色设定、当前状态和最新一轮对话，判断角色状态中哪些字段发生了变化，只输出需要修改的字段。")
        appendLine("规则：")
        appendLine("- 只输出本轮对话中有明确证据的变化字段；没有变化输出 {}")
        appendLine("- 未输出的字段保持原值，不要重写、润色或补全")
        appendLine("- 不得凭空编造；roleName 是只读锚点，禁止输出")
        appendLine("- 每个字段值简洁，遵守字数上限；某字段变为空（物品用完、心事已了、伪装卸下等）时输出空字符串 \"\"")
        appendLine("输出格式（严格 JSON，不要输出任何其他内容）：")
        appendLine("{\"patch\":{\"字段键\":\"新值\"}}")
    }

    private fun buildUserPrompt(
        roleCard: RoleCardEntity,
        currentFields: Map<String, String>,
        anchor: UserDialogueHistoryEntity
    ): String = buildString {
        appendLine("# 角色设定（静态参考）")
        appendLine("角色名：${roleCard.roleName}")
        appendLine("性别：${roleCard.roleSex}　年龄：${roleCard.roleAge}")
        roleCard.dialogueScene?.takeIf { it.isNotBlank() }?.let { appendLine("世界观：$it") }
        roleCard.customContent?.takeIf { it.isNotBlank() }?.let { appendLine("初始资料：$it") }
        roleCard.personality?.takeIf { it.isNotBlank() }?.let { appendLine("初始性情：$it") }
        appendLine()
        appendLine("# 当前状态（JSON）")
        appendLine(RoleStateSchema.toJson(currentFields))
        appendLine()
        appendLine("# 本轮对话")
        appendLine("用户：${anchor.userDialogue.orEmpty().take(MAX_DIALOGUE_CHARS)}")
        val speaker = currentFields["currentName"]?.takeIf { it.isNotBlank() } ?: roleCard.roleName
        appendLine("$speaker：${anchor.systemDialogue.orEmpty().take(MAX_DIALOGUE_CHARS)}")
        appendLine()
        appendLine("# 可更新字段与字数上限")
        for (spec in RoleStateSchema.FIELDS) {
            if (spec.patchable) {
                appendLine("- ${spec.key}（${spec.label}）≤${spec.maxChars}字")
            }
        }
        appendLine()
        appendLine("请只输出 JSON patch。")
    }

    private fun stripThink(content: String): String =
        Regex("<think>.*?</think>", RegexOption.DOT_MATCHES_ALL).replace(content, "").trim()
}
