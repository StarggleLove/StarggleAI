package com.ai.stargglechat.data.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 验证故事进展记忆解析器 [AdventureAgentService.parseMemoryResponse] 与
 * 地点提取 [AdventureAgentService.extractMentionedLocations]：
 * - [EVENTS]/[SUMMARY] 区块提取与容错兜底
 * - 剔除 LLM 回显的标题行/指令行/无事件占位（泄漏标签回归）
 * - 超长摘要 take(maxChars) 截断
 * - 位置提取兼容旧叙事散文 + 新高密度事实条「位置：X」
 */
class AdventureAgentMemoryParseTest {

    // ==================== parseMemoryResponse：区块提取 ====================

    @Test
    fun `fact lines parsed from SUMMARY`() {
        val raw = """
            [EVENTS]
            - 主角抵达北山 | 客栈→北山 | 无 | 主线推进
            [SUMMARY]
            - 位置：客栈大厅
            - 获得：黑铁钥匙
            - 任务：护送商队至北山
            - 与李铁匠结怨
        """.trimIndent()

        val (events, summary) = AdventureAgentService.parseMemoryResponse(raw, 1000)

        assertEquals("事件行应解析为 1 条", listOf("主角抵达北山 | 客栈→北山 | 无 | 主线推进"), events)
        assertEquals(
            "SUMMARY 事实条逐行保留",
            "- 位置：客栈大厅\n- 获得：黑铁钥匙\n- 任务：护送商队至北山\n- 与李铁匠结怨",
            summary
        )
    }

    @Test
    fun `leaked summary label line is stripped`() {
        val raw = """
            [SUMMARY]
            故事进展记忆内容（1000字以内）
            - 位置：客栈
        """.trimIndent()

        val (_, summary) = AdventureAgentService.parseMemoryResponse(raw, 1000)

        assertEquals("泄漏的标题行必须剔除", "- 位置：客栈", summary)
    }

    @Test
    fun `instruction echo line is stripped`() {
        val raw = """
            [SUMMARY]
            直接输出事实条目，不要输出标题行
            - 位置：北山
        """.trimIndent()

        val (_, summary) = AdventureAgentService.parseMemoryResponse(raw, 1000)

        assertEquals("指令回显行必须剔除", "- 位置：北山", summary)
    }

    @Test
    fun `no new event placeholder filtered from events`() {
        val raw = """
            [EVENTS]
            - 无新事件
            [SUMMARY]
            - 位置：客栈
        """.trimIndent()

        val (events, summary) = AdventureAgentService.parseMemoryResponse(raw, 1000)

        assertTrue("无新事件占位应被过滤", events.isEmpty())
        assertEquals("- 位置：客栈", summary)
    }

    @Test
    fun `no new event placeholder filtered from summary`() {
        val raw = """
            [SUMMARY]
            - 无新事件
            - 位置：客栈
        """.trimIndent()

        val (_, summary) = AdventureAgentService.parseMemoryResponse(raw, 1000)

        assertEquals("SUMMARY 内的无事件占位应被过滤", "- 位置：客栈", summary)
    }

    @Test
    fun `summary truncated by maxChars`() {
        val longFact = "- 位置：" + "字".repeat(1200)
        val raw = "[SUMMARY]\n$longFact"

        val (_, summary) = AdventureAgentService.parseMemoryResponse(raw, 1000)

        assertTrue("摘要应截断到 maxSummaryChars", summary.length <= 1000)
        assertTrue("截断后仍保留事实条前缀", summary.startsWith("- 位置："))
    }

    @Test
    fun `no sections falls back to whole raw`() {
        val raw = "没有任何标记的原始文本"

        val (events, summary) = AdventureAgentService.parseMemoryResponse(raw, 1000)

        assertTrue("无标记时事件应为空", events.isEmpty())
        assertEquals("无标记时整体兜底", raw, summary)
    }

    @Test
    fun `events present but no summary content uses substringAfter`() {
        val raw = """
            [EVENTS]
            - 事件A
            [SUMMARY]
        """.trimIndent()

        val (events, summary) = AdventureAgentService.parseMemoryResponse(raw, 1000)

        assertEquals(listOf("事件A"), events)
        assertEquals("有事件无 SUMMARY 内容时兜底为空", "", summary)
    }

    // ==================== extractMentionedLocations：两种格式 ====================

    @Test
    fun `fact line location extracted`() {
        val locations = AdventureAgentService.extractMentionedLocations("- 位置：北山断崖")

        assertTrue("事实条位置应提取", locations.contains("北山断崖"))
    }

    @Test
    fun `prose location still extracted`() {
        val locations = AdventureAgentService.extractMentionedLocations("主角来到了客栈，随后进入北山")

        assertTrue("散文位置应提取", locations.contains("客栈"))
        assertTrue("散文位置应提取", locations.contains("北山"))
    }

    @Test
    fun `prose and fact locations both extracted from mixed summary`() {
        val locations = AdventureAgentService.extractMentionedLocations(
            "- 位置：北山断崖\n主角进入了客栈"
        )

        assertTrue("事实条位置应提取", locations.contains("北山断崖"))
        assertTrue("散文位置应提取", locations.contains("客栈"))
    }

    @Test
    fun `locations shorter than 2 chars filtered`() {
        val locations = AdventureAgentService.extractMentionedLocations("- 位置：北")

        assertFalse("过短地点应被过滤", locations.contains("北"))
    }
}
