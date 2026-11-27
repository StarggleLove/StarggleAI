package com.ai.stargglechat.network.service

import org.junit.Assert.*
import org.junit.Test

/**
 * RoomAIService 单元测试
 *
 * 核心覆盖 dealOutMsg — 清洗 LLM 输出的 15+ 条规则
 * （companion object 静态方法，纯函数，无外部依赖）
 */
class RoomAIServiceTest {

    // ==================== dealOutMsg: 边界情况 ====================

    @Test
    fun `empty string returns empty`() {
        assertEquals("", RoomAIService.dealOutMsg("", "任何角色"))
    }

    @Test
    fun `blank string returns empty`() {
        assertEquals("", RoomAIService.dealOutMsg("   ", "角色"))
    }

    @Test
    fun `normal text passes through unchanged`() {
        val input = "前方出现了一座古老的城堡。"
        assertEquals(input, RoomAIService.dealOutMsg(input, "Mark"))
    }

    // ==================== 基础字符替换 ====================

    @Test
    fun `strip asterisks`() {
        val input = "她**微笑**着点头。"
        val result = RoomAIService.dealOutMsg(input, "Mark")
        assertFalse("Must not contain *", result.contains("*"))
        assertTrue("Must preserve 微笑", result.contains("微笑"))
    }

    @Test
    fun `convert angle brackets to parentheses`() {
        val input = "<思考>这很危险</思考>"
        val result = RoomAIService.dealOutMsg(input, "Mark")
        assertFalse("Must not contain <", result.contains("<"))
        assertFalse("Must not contain >", result.contains(">"))
        assertTrue("Must contain ( as replacement", result.contains("("))
        assertTrue("Must contain ) as replacement", result.contains(")"))
    }

    @Test
    fun `strip ASCII double quotes`() {
        val text = "她\"轻声\"说道。"
        val result = RoomAIService.dealOutMsg(text, "Mark")
        assertFalse("Must not contain double quote", result.contains("\""))
    }

    @Test
    fun `strip self-prefix with Chinese colon`() {
        val input = "我:大家好，我是新来的冒险者。"
        val result = RoomAIService.dealOutMsg(input, "Mark")
        assertFalse("Must not contain 我:", result.contains("我:"))
    }

    // ==================== 引号标准化 ====================

    @Test
    fun `curly double quotes converted to corner brackets`() {
        // " (U+201C) → 「, " (U+201D) → 」
        val input = "“你好”"
        val result = RoomAIService.dealOutMsg(input, "Mark")
        assertEquals("「你好」", result)
    }

    @Test
    fun `ASCII double quote is stripped from output`() {
        // \" is removed by .replace("\"", "") before 。"→" rule can match
        val result = RoomAIService.dealOutMsg("。" + "\"", "Mark")
        assertFalse("Result must not contain double quote", result.contains("\""))
        // After removing \", only the period remains
    }

    @Test
    fun `corner brackets survive rule chain intact`() {
        // Standard corner brackets should pass through unchanged
        val input = "「你好」"
        val result = RoomAIService.dealOutMsg(input, "Mark")
        assertEquals("「你好」", result)
    }

    // ==================== 角色名前缀去除 ====================

    @Test
    fun `strip role name with Chinese colon prefix`() {
        val input = "艾琳：你们好，旅行者们。"
        val result = RoomAIService.dealOutMsg(input, "艾琳")
        assertFalse("Must not contain role name prefix with ：", result.contains("艾琳："))
        assertTrue("Must preserve message body", result.contains("你们好"))
    }

    @Test
    fun `strip role name with English colon prefix`() {
        val input = "艾琳:你们好。"
        val result = RoomAIService.dealOutMsg(input, "艾琳")
        assertFalse("Must not contain role name prefix with :", result.contains("艾琳:"))
    }

    @Test
    fun `strip role name with spaces after trimming`() {
        // roleName = "艾 琳" → trimmed to "艾琳" → remove "艾琳："
        val input = "艾琳：你们好。"
        val result = RoomAIService.dealOutMsg(input, "艾 琳")
        assertFalse("Must not contain spaced role name prefix", result.contains("艾琳："))
    }

    @Test
    fun `role name in body is NOT stripped`() {
        val input = "她看向艾琳，点了点头。"
        val result = RoomAIService.dealOutMsg(input, "Mark")
        assertTrue("Role name in body must be preserved", result.contains("艾琳"))
    }

    // ==================== 空白符合并 ====================

    @Test
    fun `collapse multiple spaces to single space`() {
        val input = "前方    出现了    一座  城堡。"
        val result = RoomAIService.dealOutMsg(input, "Mark")
        assertEquals("前方 出现了 一座 城堡。", result)
    }

    @Test
    fun `collapse tabs and newlines to single space`() {
        val input = "第一行\n\t第二行\n\n第三行"
        val result = RoomAIService.dealOutMsg(input, "Mark")
        assertEquals("第一行 第二行 第三行", result)
    }

    // ==================== 数字标点规范化 ====================

    @Test
    fun `replace number followed by right paren with comma`() {
        val input = "获得了100)金币和50)经验"
        val result = RoomAIService.dealOutMsg(input, "Mark")
        assertEquals("获得了100，金币和50，经验", result)
    }

    @Test
    fun `replace number followed by fullwidth right paren with comma`() {
        val fullwidthParen = "第1" + "）" + "条规则和第2" + "）" + "条规则"
        val result = RoomAIService.dealOutMsg(fullwidthParen, "Mark")
        assertTrue("Must replace 1）with comma", result.contains("1，"))
        assertTrue("Must replace 2）with comma", result.contains("2，"))
    }

    @Test
    fun `multi-digit number followed by paren`() {
        val input = "伤害值12345)确认"
        val result = RoomAIService.dealOutMsg(input, "Mark")
        assertEquals("伤害值12345，确认", result)
    }

    // ==================== 重复标点合并 ====================

    @Test
    fun `deduplicate repeated exclamation marks`() {
        val result = RoomAIService.dealOutMsg("什么！！！", "Mark")
        assertEquals("什么！", result)
    }

    @Test
    fun `deduplicate repeated commas`() {
        val result = RoomAIService.dealOutMsg("然后，，，他走了", "Mark")
        assertEquals("然后，他走了", result)
    }

    @Test
    fun `deduplicate repeated periods`() {
        val result = RoomAIService.dealOutMsg("结束。。。", "Mark")
        assertEquals("结束。", result)
    }

    @Test
    fun `exclamation then question mark keeps exclamation only`() {
        val result = RoomAIService.dealOutMsg("真的吗！？", "Mark")
        assertEquals("真的吗！", result)
    }

    @Test
    fun `period then comma sequence keeps period`() {
        val result = RoomAIService.dealOutMsg("好的。，，", "Mark")
        assertEquals("好的。", result)
    }
    @Test
    fun `question then period keeps question`() {
        val result = RoomAIService.dealOutMsg("是吗？。", "Mark")
        assertEquals("是吗？", result)
    }

    // ==================== 开头标点移除 ====================

    @Test
    fun `strip leading commas`() {
        val result = RoomAIService.dealOutMsg("，，，开始了。", "Mark")
        assertEquals("开始了。", result)
    }

    @Test
    fun `strip leading exclamation marks`() {
        val result = RoomAIService.dealOutMsg("！！小心！", "Mark")
        assertEquals("小心！", result)
    }

    // ==================== 末尾标点优化 ====================

    @Test
    fun `end punctuation prioritizes exclamation`() {
        val result = RoomAIService.dealOutMsg("快跑！。，", "Mark")
        assertEquals("快跑！", result)
    }

    @Test
    fun `end punctuation prioritizes question mark`() {
        val result = RoomAIService.dealOutMsg("真的吗？。", "Mark")
        assertEquals("真的吗？", result)
    }

    @Test
    fun `end punctuation consolidates mixed trailing marks`() {
        val result = RoomAIService.dealOutMsg("结束。。，", "Mark")
        assertEquals("结束。", result)
    }

    @Test
    fun `end punctuation keeps period`() {
        val result = RoomAIService.dealOutMsg("好的。，", "Mark")
        assertEquals("好的。", result)
    }

    // ==================== 综合场景 ====================

    @Test
    fun `comprehensive cleaning of messy LLM output`() {
        val messy = "Mark：*微笑*着说道<这里很危险>大家\"小心\"啊！！！"

        val result = RoomAIService.dealOutMsg(messy, "Mark")

        assertFalse("Must not contain *", result.contains("*"))
        assertFalse("Must not contain <", result.contains("<"))
        assertFalse("Must not contain >", result.contains(">"))
        assertFalse("Must not contain \"", result.contains("\""))
        assertTrue("Must contain 微笑", result.contains("微笑"))
        assertTrue("Must contain 这里很危险", result.contains("这里很危险"))
    }

    @Test
    fun `dealOutMsg is idempotent`() {
        val input = "她\"微笑\"着说道<轻声>：你好。，！"
        val first = RoomAIService.dealOutMsg(input, "Mark")
        val second = RoomAIService.dealOutMsg(first, "Mark")
        assertEquals("Double cleaning should produce same result", first, second)
    }

    @Test
    fun `text with only punctuation becomes empty`() {
        val result = RoomAIService.dealOutMsg("！！。，", "Mark")
        assertEquals("", result)
    }
}
