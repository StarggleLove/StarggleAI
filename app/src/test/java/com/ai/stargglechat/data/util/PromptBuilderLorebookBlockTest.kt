package com.ai.stargglechat.data.util

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * V2/V3 扩展段块（世界书/性格/对话示例/末尾指令）的渲染位置与空值语义单测。
 */
class PromptBuilderLorebookBlockTest {

    private fun build(
        lorebookBlock: String? = null,
        personality: String? = null,
        mesExample: String? = null,
        postHistoryInstructions: String? = null
    ): String = PromptBuilder.setDarkCatData(
        userName = "测试用户",
        roleName = "林夏",
        customContent = "角色设定",
        worldSettingsStr = "场景设定文本",
        roleReplyLength = 200,
        lorebookBlock = lorebookBlock,
        personality = personality,
        mesExample = mesExample,
        postHistoryInstructions = postHistoryInstructions
    )

    @Test
    fun `lorebook block rendered between world settings and additional info`() {
        val prompt = build(lorebookBlock = "<lorebook>\n北境常年积雪\n</lorebook>")
        assertTrue(prompt.contains("世界书补充设定："))
        val worldEnd = prompt.indexOf("</world_settings>")
        val loreStart = prompt.indexOf("<lorebook>")
        val loreEnd = prompt.indexOf("</lorebook>")
        val addStart = prompt.indexOf("<additional_info>")
        assertTrue(worldEnd in 0 until loreStart)
        assertTrue(loreEnd in (loreStart + 1) until addStart)
    }

    @Test
    fun `blank lorebook renders no tag`() {
        assertFalse(build().contains("<lorebook>"))
        assertFalse(build(lorebookBlock = "").contains("<lorebook>"))
        assertFalse(build(lorebookBlock = "   ").contains("<lorebook>"))
    }

    @Test
    fun `personality rendered right after char description`() {
        val prompt = build(personality = "冷静克制")
        assertTrue(prompt.contains("<charPersonality>"))
        assertTrue(prompt.contains("冷静克制"))
        val descEnd = prompt.indexOf("</char_description>")
        val pStart = prompt.indexOf("<charPersonality>")
        assertTrue(descEnd in 0 until pStart)
    }

    @Test
    fun `mes example rendered before world settings`() {
        val prompt = build(mesExample = "<START>\n示例对话")
        assertTrue(prompt.contains("<dialogue_examples>"))
        val exEnd = prompt.indexOf("</dialogue_examples>")
        val worldStart = prompt.indexOf("<world_settings>")
        assertTrue(exEnd in 0 until worldStart)
    }

    @Test
    fun `post history instructions appended before json instruction`() {
        val prompt = build(postHistoryInstructions = "保持中文回复")
        assertTrue(prompt.contains("<post_history_instructions>"))
        val phiEnd = prompt.indexOf("</post_history_instructions>")
        val jsonStart = prompt.indexOf("请以json格式进行输出")
        assertTrue(phiEnd in 0 until jsonStart)
    }

    @Test
    fun `oversized mes example truncated to budget`() {
        val longExample = "x".repeat(3000)
        val prompt = build(mesExample = longExample)
        assertTrue(prompt.contains("已截断"))
        // 预算 1200 + 标签与截断标记的开销
        val blockStart = prompt.indexOf("<dialogue_examples>")
        val blockEnd = prompt.indexOf("</dialogue_examples>")
        assertTrue((blockEnd - blockStart) < 1400)
    }

    @Test
    fun `legacy callers without new params build prompt without extension tags`() {
        val prompt = PromptBuilder.setDarkCatData(
            userName = "测试用户",
            roleName = "林夏",
            customContent = "角色设定",
            worldSettingsStr = "场景设定文本",
            roleReplyLength = 200
        )
        assertFalse(prompt.contains("<lorebook>"))
        assertFalse(prompt.contains("<charPersonality>"))
        assertFalse(prompt.contains("<dialogue_examples>"))
        assertFalse(prompt.contains("<post_history_instructions>"))
        assertTrue(prompt.contains("<char_description>"))
        assertTrue(prompt.contains("<world_settings>"))
    }
}
