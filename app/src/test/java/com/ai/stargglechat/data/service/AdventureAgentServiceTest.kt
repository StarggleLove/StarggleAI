package com.ai.stargglechat.data.service

import org.junit.Assert.*
import org.junit.Test

/**
 * AdventureAgentService 单元测试
 *
 * 覆盖：
 * - cleanAdventureReply 的 <think> 标签剥离正则（步骤 1）
 *
 * 注：
 * - adventureReplyStream 依赖完整数据层 + LLM 调用层，
 *   适合在 androidTest 设备测试中覆盖
 */
class AdventureAgentServiceTest {

    // ==================== think 标签剥离正则 ====================

    /**
     * 使用与 [AdventureAgentService.cleanAdventureReply] 步骤 1 完全相同的正则表达式。
     * 源码表达式: Regex("<think>.*?</think>", RegexOption.DOT_MATCHES_ALL)
     */
    private fun stripThinkTags(text: String): String {
        return Regex("<think>.*?</think>", RegexOption.DOT_MATCHES_ALL).replace(text, "")
    }

    @Test
    fun `stripThinkTags removes simple think block`() {
        val cleaned = stripThinkTags("<think>一些思考</think>冒险者走进了洞穴。")
        assertEquals("冒险者走进了洞穴。", cleaned.trim())
    }

    @Test
    fun `stripThinkTags removes multiline think block`() {
        val cleaned = stripThinkTags("""
            <think>
            第一行思考
            第二行思考
        </think>
        冒险者来到了村口。
        """.trimIndent())

        assertFalse("Must not contain think tag", cleaned.contains("<think>"))
        assertTrue("Must contain story content", cleaned.contains("冒险者来到了村口"))
    }

    @Test
    fun `stripThinkTags handles text without think block`() {
        val text = "冒险者继续前行，前方出现了巨龙的影子。"
        assertEquals(text, stripThinkTags(text))
    }

    @Test
    fun `stripThinkTags removes multiple think blocks`() {
        val cleaned = stripThinkTags("<think>A</think>前方。<think>B</think>后方。")

        assertFalse("Must not contain any think tag", cleaned.contains("<think>"))
        assertTrue("Must contain content between blocks", cleaned.contains("前方"))
        assertTrue("Must contain content after blocks", cleaned.contains("后方"))
    }

    @Test
    fun `stripThinkTags does not remove uppercase THINK`() {
        // 当前 Regex 区分大小写，大写不匹配。记录此行为。
        val cleaned = stripThinkTags("<THINK>大写</THINK>内容")
        assertTrue("Uppercase THINK is NOT stripped by current regex (case-sensitive)", cleaned.contains("<THINK>"))
    }

    @Test
    fun `stripThinkTags does not match unclosed think tag`() {
        val text = "<think>未闭合 前方有怪物。"
        assertEquals(text, stripThinkTags(text))
    }

    @Test
    fun `stripThinkTags handles text that is only a think block`() {
        val cleaned = stripThinkTags("<think>纯思考</think>")
        assertTrue("Result should be blank", cleaned.isBlank())
    }
}
