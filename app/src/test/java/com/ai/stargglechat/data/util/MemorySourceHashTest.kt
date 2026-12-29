// app/src/test/java/com/ai/stargglechat/data/util/MemorySourceHashTest.kt
package com.ai.stargglechat.data.util

import com.ai.stargglechat.data.local.entity.UserDialogueHistoryEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

/**
 * 记忆总结版本戳：只由「轮次内容身份」三字段决定——
 * 用户文本、角色回复文本、活跃变体下标。
 * 精炼状态/时间戳等总结任务自身会改的字段不得影响哈希（否则任务自我失效）。
 */
class MemorySourceHashTest {

    private fun history(
        user: String? = "我们去山顶吧",
        system: String? = "好，我随你上山。",
        variantIndex: Int? = null,
        isRefined: String = "0",
        isRefinedSummary: String = "0",
        refiningDialogue: String? = null,
        dialogueTime: Long = 1L
    ) = UserDialogueHistoryEntity(
        historyId = "h1", roleId = "r1", userId = "u1", sceneId = "s1",
        userDialogue = user ?: "",
        systemDialogue = system,
        isRefined = isRefined,
        isRefinedSummary = isRefinedSummary,
        refiningDialogue = refiningDialogue,
        dialogueTime = dialogueTime,
        systemDialogueVariantIndex = variantIndex
    )

    @Test
    fun `hash is deterministic for identical content`() {
        assertEquals(MemorySourceHash.of(history()), MemorySourceHash.of(history()))
    }

    @Test
    fun `hash changes when user dialogue changes`() {
        assertNotEquals(
            MemorySourceHash.of(history(user = "原文")),
            MemorySourceHash.of(history(user = "改写"))
        )
    }

    @Test
    fun `hash changes when system dialogue changes or is cleared`() {
        assertNotEquals(
            MemorySourceHash.of(history(system = "回复A")),
            MemorySourceHash.of(history(system = "回复B"))
        )
        assertNotEquals(
            MemorySourceHash.of(history(system = "回复A")),
            MemorySourceHash.of(history(system = null))
        )
    }

    @Test
    fun `hash changes when active variant index changes`() {
        assertNotEquals(
            MemorySourceHash.of(history(variantIndex = 0)),
            MemorySourceHash.of(history(variantIndex = 1))
        )
        assertNotEquals(
            MemorySourceHash.of(history(variantIndex = 0)),
            MemorySourceHash.of(history(variantIndex = null))
        )
    }

    @Test
    fun `hash ignores refinement fields and timestamps`() {
        // 总结任务自身会写 isRefinedSummary/refiningDialogue/isRefined/dialogueTime，不得使哈希变化
        val before = history()
        val during = history(
            isRefined = "1",
            isRefinedSummary = "2",
            refiningDialogue = "历史对话信息总结中...",
            dialogueTime = 999L
        )
        assertEquals(MemorySourceHash.of(before), MemorySourceHash.of(during))
    }

    @Test
    fun `null and empty system dialogue hash differently`() {
        val withNull = history(system = null)
        val withEmpty = history(system = null).copy(systemDialogue = "")
        assertNotEquals(MemorySourceHash.of(withNull), MemorySourceHash.of(withEmpty))
    }
}
