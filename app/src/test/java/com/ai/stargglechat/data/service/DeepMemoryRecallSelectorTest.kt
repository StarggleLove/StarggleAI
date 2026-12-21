// app/src/test/java/com/ai/stargglechat/data/service/DeepMemoryRecallSelectorTest.kt
package com.ai.stargglechat.data.service

import com.ai.stargglechat.data.service.DeepMemoryRecallSelector.Companion.DEFAULT_ENTRY_CHARS
import com.ai.stargglechat.data.service.DeepMemoryRecallSelector.Companion.DEFAULT_THRESHOLD
import com.ai.stargglechat.data.service.DeepMemoryRecallSelector.Companion.DEFAULT_TOP_K
import com.ai.stargglechat.data.service.DeepMemoryRecallSelector.Companion.QUERY_LIMIT
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.sqrt

/**
 * 深度记忆 top-k 召回选择器契约：
 * - 阈值过滤（严格大于 0.65）+ 相似度降序 + top-k 截断
 * - 排除最近对话窗口内的记录（已在 HisChat 注入，不得重复进【往事回忆】）
 * - 维度不符（查询侧/候选侧）一律跳过，零向量因余弦恒 0 自然不命中
 * - 渲染：多行带序号换行分隔；单条超长截断加省略号；缺失一侧省略
 */
class DeepMemoryRecallSelectorTest {

    private val dim = 4
    private val selector = DeepMemoryRecallSelector()

    // ========== 基础工具 ==========

    /** 与被测实现无关的朴素余弦，测试里充当注入的 cosine lambda */
    private fun cosine(a: FloatArray, b: FloatArray): Float {
        var dot = 0f; var na = 0f; var nb = 0f
        for (i in a.indices) { dot += a[i] * b[i]; na += a[i] * a[i]; nb += b[i] * b[i] }
        val denom = sqrt(na.toDouble()) * sqrt(nb.toDouble())
        if (denom < 1e-8) return 0f
        return (dot / denom).toFloat()
    }

    private fun candidate(id: String, vector: FloatArray): RecallCandidate =
        RecallCandidate(historyId = id, vector = vector, userText = "用户消息$id", systemText = "角色回复$id")

    private fun select(
        query: FloatArray,
        candidates: List<RecallCandidate>,
        excluded: Set<String> = emptySet(),
        topK: Int = DEFAULT_TOP_K
    ): List<RecalledMemory> =
        DeepMemoryRecallSelector(topK = topK)
            .select(query, candidates, excluded, dim, ::cosine)

    // ========== select ==========

    @Test
    fun `select returns empty when no candidate passes threshold`() {
        val query = floatArrayOf(1f, 0f, 0f, 0f)
        val candidates = listOf(
            candidate("b", floatArrayOf(0f, 1f, 0f, 0f)),                 // 相似度 0
            candidate("d", floatArrayOf(0.6f, 0.8f, 0f, 0f))              // 相似度 0.6 < 0.65
        )
        assertTrue(select(query, candidates).isEmpty())
    }

    @Test
    fun `select returns matches sorted by similarity descending`() {
        val query = floatArrayOf(1f, 0f, 0f, 0f)
        val candidates = listOf(
            candidate("c", floatArrayOf(0.8f, 0.6f, 0f, 0f)),             // 0.8
            candidate("a", floatArrayOf(1f, 0f, 0f, 0f)),                 // 1.0
            candidate("d", floatArrayOf(0.6f, 0.8f, 0f, 0f))              // 0.6，被阈值过滤
        )
        val result = select(query, candidates)
        assertEquals(listOf("a", "c"), result.map { it.historyId })
        assertTrue(result[0].similarity > result[1].similarity)
    }

    @Test
    fun `select respects topK smaller than match count`() {
        val query = floatArrayOf(1f, 0f, 0f, 0f)
        val candidates = listOf(
            candidate("a", floatArrayOf(1f, 0f, 0f, 0f)),                 // 1.0
            candidate("e", floatArrayOf(0.94f, 0.34f, 0f, 0f)),           // ≈0.94
            candidate("c", floatArrayOf(0.8f, 0.6f, 0f, 0f))              // 0.8
        )
        val result = select(query, candidates, topK = 2)
        assertEquals(listOf("a", "e"), result.map { it.historyId })
    }

    @Test
    fun `select excludes candidates within recent window`() {
        val query = floatArrayOf(1f, 0f, 0f, 0f)
        val candidates = listOf(
            candidate("a", floatArrayOf(1f, 0f, 0f, 0f)),                 // 窗口内，最强也应被排除
            candidate("c", floatArrayOf(0.8f, 0.6f, 0f, 0f))
        )
        val result = select(query, candidates, excluded = setOf("a"))
        assertEquals(listOf("c"), result.map { it.historyId })
    }

    @Test
    fun `select skips candidates with mismatched dimension`() {
        val query = floatArrayOf(1f, 0f, 0f, 0f)
        val candidates = listOf(candidate("bad", floatArrayOf(1f, 0f, 0f)))  // 3 维 ≠ dim
        assertTrue(select(query, candidates).isEmpty())
    }

    @Test
    fun `select returns empty when query dimension mismatches`() {
        val query = floatArrayOf(1f, 0f, 0f)                                  // 查询侧维度不符
        val candidates = listOf(candidate("a", floatArrayOf(1f, 0f, 0f, 0f)))
        assertTrue(select(query, candidates).isEmpty())
    }

    @Test
    fun `select skips zero vectors naturally by threshold`() {
        val query = floatArrayOf(1f, 0f, 0f, 0f)
        val candidates = listOf(candidate("zero", FloatArray(dim)))           // 全零向量余弦恒 0
        assertTrue(select(query, candidates).isEmpty())
    }

    // ========== render ==========

    @Test
    fun `renderMemories numbers entries and joins with newline`() {
        val memories = listOf(
            RecalledMemory("a", 0.9f, "第一条"),
            RecalledMemory("b", 0.7f, "第二条")
        )
        assertEquals("1. 第一条\n2. 第二条", DeepMemoryRecallSelector.renderMemories(memories))
    }

    @Test
    fun `renderMemories returns empty string for no memories`() {
        assertEquals("", DeepMemoryRecallSelector.renderMemories(emptyList()))
    }

    @Test
    fun `renderEntry truncates long entries to maxEntryChars`() {
        val entry = DeepMemoryRecallSelector.renderEntry("啊".repeat(400), "短回复", DEFAULT_ENTRY_CHARS)
        assertEquals(DEFAULT_ENTRY_CHARS + 1, entry.length)  // 截断 + 省略号
        assertTrue(entry.endsWith("…"))
    }

    @Test
    fun `renderEntry keeps short entries intact`() {
        val entry = DeepMemoryRecallSelector.renderEntry("你好", "你也好", DEFAULT_ENTRY_CHARS)
        assertEquals("用户：你好 角色：你也好", entry)
    }

    @Test
    fun `renderEntry omits missing sides`() {
        assertEquals("角色：只有角色", DeepMemoryRecallSelector.renderEntry(null, "只有角色", DEFAULT_ENTRY_CHARS))
        assertEquals("用户：只有用户", DeepMemoryRecallSelector.renderEntry("只有用户", null, DEFAULT_ENTRY_CHARS))
        assertEquals("", DeepMemoryRecallSelector.renderEntry("  ", "", DEFAULT_ENTRY_CHARS))
    }

    // ========== 常量契约 ==========

    @Test
    fun `default constants match contract`() {
        assertEquals(3, DEFAULT_TOP_K)
        assertEquals(0.65f, DEFAULT_THRESHOLD, 1e-6f)
        assertEquals(500, QUERY_LIMIT)
        assertEquals(300, DEFAULT_ENTRY_CHARS)
    }
}
