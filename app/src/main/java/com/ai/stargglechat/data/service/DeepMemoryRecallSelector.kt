// data/service/DeepMemoryRecallSelector.kt
package com.ai.stargglechat.data.service

/**
 * 深度记忆 top-k 召回选择器（纯逻辑，无 Android/DB 依赖）
 *
 * 输入：查询向量 + 候选投影行（[RecallCandidate]），暴力余弦后取相似度降序的前 k 条
 * （旧实现为 top-1，多条命中时单条往事回忆覆盖不了话题关联面）。
 * cosine 以 lambda 注入：[com.ai.stargglechat.embedding.EmbeddingService] 为 private 构造单例，
 * 不可直接依赖，由调用方传 `embeddingService::cosineSimilarity`。
 *
 * @param excludedHistoryIds 最近对话窗口内的 historyId——这些内容已随 HisChat 注入，
 *        再进【往事回忆】只会重复占 token 并诱导复读，检索阶段直接排除。
 */
class DeepMemoryRecallSelector(
    private val topK: Int = DEFAULT_TOP_K,
    private val similarityThreshold: Float = DEFAULT_THRESHOLD,
    private val maxEntryChars: Int = DEFAULT_ENTRY_CHARS
) {

    companion object {
        /** 单次召回条数 */
        const val DEFAULT_TOP_K = 3

        /** 余弦命中阈值（沿用旧 top-1 路径的 0.65） */
        const val DEFAULT_THRESHOLD = 0.65f

        /** 投影查询扫描上限（最近 N 条带向量记录，防语料增长后全量载入） */
        const val QUERY_LIMIT = 500

        /** 单条往事回忆的字符上限，约束 top-k 命中时的 prompt 增量 */
        const val DEFAULT_ENTRY_CHARS = 300

        /** 渲染多条往事回忆：相似度降序带序号，换行分隔；空列表返回空串 */
        fun renderMemories(memories: List<RecalledMemory>): String =
            memories.mapIndexed { index, memory -> "${index + 1}. ${memory.text}" }
                .joinToString("\n")

        /** 渲染单条回忆文本："用户：… 角色：…"；缺失的一侧省略，两侧皆空返回空串 */
        fun renderEntry(userText: String?, systemText: String?, maxChars: Int): String {
            val userPart = userText?.trim()?.takeIf { it.isNotEmpty() }?.let { "用户：$it" }
            val sysPart = systemText?.trim()?.takeIf { it.isNotEmpty() }?.let { "角色：$it" }
            val full = listOfNotNull(userPart, sysPart).joinToString(" ")
            if (full.length <= maxChars) return full
            return full.take(maxChars) + "…"
        }
    }

    /**
     * 暴力余弦 top-k 选择。
     *
     * @param queryVector 用户消息向量，维度不符直接返回空（上游 embed 出错时不应召回）
     * @param dim 合法向量维度（EmbeddingService.EMBEDDING_DIM），不符的候选跳过
     */
    fun select(
        queryVector: FloatArray,
        candidates: List<RecallCandidate>,
        excludedHistoryIds: Set<String>,
        dim: Int,
        cosine: (FloatArray, FloatArray) -> Float
    ): List<RecalledMemory> {
        if (queryVector.size != dim) return emptyList()
        return candidates.asSequence()
            .filter { it.historyId !in excludedHistoryIds }
            .filter { it.vector.size == dim }
            .mapNotNull { candidate ->
                val similarity = cosine(queryVector, candidate.vector)
                if (similarity > similarityThreshold) {
                    RecalledMemory(
                        historyId = candidate.historyId,
                        similarity = similarity,
                        text = renderEntry(candidate.userText, candidate.systemText, maxEntryChars)
                    )
                } else {
                    null
                }
            }
            .sortedByDescending { it.similarity }
            .take(topK)
            .toList()
    }
}

/** 向量扫描行的轻量投影（对应 Dao 的 getEmbeddingRefs，替代 SELECT * 全实体载入） */
data class RecallCandidate(
    val historyId: String,
    val vector: FloatArray,
    val userText: String?,
    val systemText: String?
)

/** 一条命中的往事回忆 */
data class RecalledMemory(
    val historyId: String,
    val similarity: Float,
    val text: String
)
