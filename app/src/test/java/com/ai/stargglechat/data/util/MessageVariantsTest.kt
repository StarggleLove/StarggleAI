package com.ai.stargglechat.data.util

import com.ai.stargglechat.data.local.entity.UserDialogueHistoryEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MessageVariantsTest {

    private fun entity(
        systemDialogue: String? = "原始回复",
        isSuccess: String = "1",
        variants: String? = null,
        variantIndex: Int? = null
    ): UserDialogueHistoryEntity = UserDialogueHistoryEntity(
        historyId = "h1",
        roleId = "r1",
        userId = "u1",
        sceneId = "s1",
        userDialogue = "你好",
        systemDialogue = systemDialogue,
        isSuccess = isSuccess,
        systemDialogueVariants = variants,
        systemDialogueVariantIndex = variantIndex
    )

    // ---------- decode / encode ----------

    @Test
    fun `decode returns empty for null or malformed json`() {
        assertEquals(emptyList<String>(), MessageVariants.decode(entity(variants = null)))
        assertEquals(emptyList<String>(), MessageVariants.decode(entity(variants = "不是json")))
        assertEquals(emptyList<String>(), MessageVariants.decode(entity(variants = "{\"a\":1}")))
    }

    @Test
    fun `encode decode roundtrip preserves content`() {
        val original = listOf("第一版", "second version", "第三版\n带换行")
        val decoded = MessageVariants.decode(entity(variants = MessageVariants.encode(original)))
        assertEquals(original, decoded)
    }

    // ---------- snapshotBeforeRegenerate ----------

    @Test
    fun `snapshot captures successful reply into fresh variants`() {
        val snapshotted = MessageVariants.snapshotBeforeRegenerate(entity())
        assertEquals(listOf("原始回复"), MessageVariants.decode(snapshotted))
        assertEquals(0, snapshotted.systemDialogueVariantIndex)
        assertEquals("原始回复", snapshotted.systemDialogue)
    }

    @Test
    fun `snapshot skips failed or blank replies`() {
        val failed = MessageVariants.snapshotBeforeRegenerate(entity(systemDialogue = "错误: 超时", isSuccess = "0"))
        assertNull(failed.systemDialogueVariants)
        assertNull(failed.systemDialogueVariantIndex)

        val blank = MessageVariants.snapshotBeforeRegenerate(entity(systemDialogue = null))
        assertNull(blank.systemDialogueVariants)
    }

    @Test
    fun `snapshot keeps existing variants untouched`() {
        val existing = entity(variants = "[\"旧版一\",\"旧版二\"]", variantIndex = 1)
        val result = MessageVariants.snapshotBeforeRegenerate(existing)
        assertEquals(existing, result)
    }

    // ---------- appendedWith ----------

    @Test
    fun `append adds new candidate and moves index to last`() {
        val snapshotted = MessageVariants.snapshotBeforeRegenerate(entity())
        val appended = MessageVariants.appendedWith(snapshotted, "新版本回复")
        assertEquals(listOf("原始回复", "新版本回复"), MessageVariants.decode(appended))
        assertEquals(1, appended.systemDialogueVariantIndex)
    }

    @Test
    fun `append works even when previous generation failed without snapshot`() {
        val appended = MessageVariants.appendedWith(entity(systemDialogue = null, isSuccess = "0"), "首次成功")
        assertEquals(listOf("首次成功"), MessageVariants.decode(appended))
        assertEquals(0, appended.systemDialogueVariantIndex)
    }

    // ---------- switchedTo ----------

    @Test
    fun `switch writes selected variant back into system dialogue`() {
        val current = entity(variants = "[\"甲\",\"乙\",\"丙\"]", variantIndex = 0)
        val switched = MessageVariants.switchedTo(current, 2)
        assertEquals("丙", switched?.systemDialogue)
        assertEquals(2, switched?.systemDialogueVariantIndex)
    }

    @Test
    fun `switch returns null when index out of bounds`() {
        val current = entity(variants = "[\"甲\"]", variantIndex = 0)
        assertNull(MessageVariants.switchedTo(current, 1))
        assertNull(MessageVariants.switchedTo(current, -1))
        assertNull(MessageVariants.switchedTo(entity(), 0))
    }

    // ---------- editedActive ----------

    @Test
    fun `edit sync updates both active dialogue and variant slot`() {
        val current = entity(systemDialogue = "乙", variants = "[\"甲\",\"乙\"]", variantIndex = 1)
        val edited = MessageVariants.editedActive(current, "乙-改")
        assertEquals("乙-改", edited?.systemDialogue)
        assertEquals(listOf("甲", "乙-改"), MessageVariants.decode(edited!!))
    }

    @Test
    fun `edit sync returns null when no valid variant slot`() {
        assertNull(MessageVariants.editedActive(entity(), "新内容"))
        assertNull(MessageVariants.editedActive(entity(variants = "[\"甲\"]", variantIndex = 3), "新内容"))
    }

    // ---------- 组合场景：换三次的完整链路 ----------

    @Test
    fun `full regenerate chain accumulates all candidates`() {
        var row = entity()
        row = MessageVariants.snapshotBeforeRegenerate(row)
        row = MessageVariants.appendedWith(row, "候选二")
        row = MessageVariants.appendedWith(row, "候选三")
        row = MessageVariants.appendedWith(row, "候选四")

        val variants = MessageVariants.decode(row)
        assertEquals(listOf("原始回复", "候选二", "候选三", "候选四"), variants)
        assertEquals(3, row.systemDialogueVariantIndex)

        // 切回最初版本
        val first = MessageVariants.switchedTo(row, 0)
        assertEquals("原始回复", first?.systemDialogue)
        assertTrue(first?.systemDialogueVariantIndex == 0)
    }
}
