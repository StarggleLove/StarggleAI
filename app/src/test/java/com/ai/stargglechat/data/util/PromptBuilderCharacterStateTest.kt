package com.ai.stargglechat.data.util

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 角色实时状态段（<character_state>）渲染：非空输出在 JSON 输出契约之前，空白完全不输出。
 */
class PromptBuilderCharacterStateTest {

    private fun build(characterState: String? = null): String = PromptBuilder.setDarkCatData(
        userName = "测试用户",
        roleName = "林夏",
        customContent = "角色设定",
        worldSettingsStr = "场景设定文本",
        roleReplyLength = 200,
        characterState = characterState
    )

    @Test
    fun `character state rendered as character_state block before json output contract`() {
        val prompt = build(characterState = "所在位置与动作：崖边持剑\n持有物品：长剑")

        assertTrue(prompt.contains("角色实时状态："))
        val stateStart = prompt.indexOf("<character_state>")
        val stateEnd = prompt.indexOf("</character_state>")
        val jsonContract = prompt.indexOf("请以json格式进行输出")
        assertTrue(stateStart in 0 until stateEnd)
        assertTrue(stateEnd in 0 until jsonContract)
        assertTrue(prompt.contains("所在位置与动作：崖边持剑"))
    }

    @Test
    fun `blank character state omits tag entirely`() {
        val prompt = build(characterState = "   ")
        assertFalse(prompt.contains("<character_state>"))
        assertFalse(prompt.contains("</character_state>"))
    }

    @Test
    fun `null character state omits tag entirely`() {
        val prompt = build(characterState = null)
        assertFalse(prompt.contains("<character_state>"))
    }

    @Test
    fun `overly long character state is truncated`() {
        val prompt = build(characterState = "长".repeat(700))
        assertTrue(prompt.contains("已截断"))
    }
}
