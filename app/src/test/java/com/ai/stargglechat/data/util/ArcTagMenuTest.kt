package com.ai.stargglechat.data.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 验证弧线剧情标签菜单（2026-09-08 剧情核心/爽点主张）：
 * 1. 题材分流：超凡 tagList → 超凡池（含杀人夺宝/神器认主，不含言情专属）；
 *    现代非超凡 tagList → 现代池（含追妻火葬场/先婚后爱，剔除硬超凡5条），附表现语境转译说明
 * 2. 剔除标签两池均不含：智商碾压（渲染层退化嘴炮）、持之以恒（性格非剧情）
 * 3. 特殊口径标注在场：不劳而获（连环计智取，禁纯天降白给——用户裁决）、无所不能（观感型，禁全知全能）
 * 4. 现代池无重复标签（用户30条与超凡池通用标签去重合并）
 */
class ArcTagMenuTest {

    @Test
    fun `supernatural taglist gets supernatural pool`() {
        val menu = GenrePromptConfig.getArcTagMenu("玄幻,仙侠")
        assertTrue("hard supernatural tags must be present", menu.contains("杀人夺宝"))
        assertTrue(menu.contains("神器认主"))
        assertTrue(menu.contains("力压群雄"))
        assertFalse("romance-only tag must not leak into supernatural pool", menu.contains("追妻火葬场"))
        assertFalse(menu.contains("先婚后爱"))
    }

    @Test
    fun `modern taglist gets modern pool with translation note`() {
        val menu = GenrePromptConfig.getArcTagMenu("都市,言情")
        assertTrue("romance tags must be present", menu.contains("追妻火葬场"))
        assertTrue(menu.contains("先婚后爱"))
        assertTrue(menu.contains("误会重重"))
        assertFalse("hard supernatural tags excluded from modern pool", menu.contains("杀人夺宝"))
        assertFalse(menu.contains("神器认主"))
        assertFalse(menu.contains("一击必杀"))
        assertTrue("modern pool must carry translation note", menu.contains("转译"))
        assertTrue(menu.contains("社会位置"))
    }

    @Test
    fun `removed tags absent from both pools`() {
        listOf("玄幻", "都市,言情").forEach { tagList ->
            val menu = GenrePromptConfig.getArcTagMenu(tagList)
            assertFalse("removed tag 智商碾压 must not appear ($tagList)", menu.contains("智商碾压"))
            assertFalse("removed tag 持之以恒 must not appear ($tagList)", menu.contains("持之以恒"))
        }
    }

    @Test
    fun `null taglist defaults to supernatural pool`() {
        val menu = GenrePromptConfig.getArcTagMenu(null)
        assertTrue(menu.contains("杀人夺宝"))
        assertFalse(menu.contains("追妻火葬场"))
    }

    @Test
    fun `special annotations present for ruled tags`() {
        val menu = GenrePromptConfig.getArcTagMenu("玄幻")
        assertTrue("不劳而获 special ruling must be annotated", menu.contains("不劳而获"))
        assertTrue(menu.contains("连环计"))
        assertTrue("无所不能 special ruling must be annotated", menu.contains("无所不能"))
        assertTrue(menu.contains("全知全能"))
    }

    @Test
    fun `modern pool has no duplicate tags`() {
        val menu = GenrePromptConfig.getArcTagMenu("都市")
        val tags = menu.substringBefore("\n").split("、").map { it.trim() }.filter { it.isNotBlank() }
        assertEquals("modern pool tags must be unique", tags.size, tags.distinct().size)
    }

    @Test
    fun `supernatural pool has no duplicate tags`() {
        val menu = GenrePromptConfig.getArcTagMenu("玄幻")
        val tags = menu.substringBefore("\n").split("、").map { it.trim() }.filter { it.isNotBlank() }
        assertEquals("supernatural pool tags must be unique", tags.size, tags.distinct().size)
    }
}
