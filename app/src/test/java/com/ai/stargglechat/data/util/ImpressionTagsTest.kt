package com.ai.stargglechat.data.util

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 固化 [normalizeImpressionTags] 归一化口径：
 * - 空/空白输入保持空白
 * - 标准半角逗号标签原样保留
 * - 全角逗号「，」统一转半角
 * - 空段与首尾空格剔除
 * - 精确重复标签去重（保留首次出现）
 * - 超过 50 个标签硬截断到前 50 个
 */
class ImpressionTagsTest {

    @Test
    fun `empty and blank input stays blank`() {
        assertEquals("", normalizeImpressionTags(""))
        assertEquals("", normalizeImpressionTags("  "))
    }

    @Test
    fun `normal half width tag list is preserved`() {
        assertEquals(
            "京都人,很帅,单人,喜欢吃鱼,火灵根,练气三层,能打练气五层,天马武馆教练,持有东皇钟",
            normalizeImpressionTags("京都人,很帅,单人,喜欢吃鱼,火灵根,练气三层,能打练气五层,天马武馆教练,持有东皇钟")
        )
    }

    @Test
    fun `full width comma is normalized to half width`() {
        assertEquals("京都人,很帅,单人", normalizeImpressionTags("京都人，很帅，单人"))
    }

    @Test
    fun `blank segments and surrounding spaces are dropped`() {
        assertEquals("京都人,很帅", normalizeImpressionTags("  京都人 , , 很帅  ,"))
    }

    @Test
    fun `exact duplicates are removed keeping first occurrence`() {
        assertEquals("很帅,京都人", normalizeImpressionTags("很帅,京都人,很帅"))
    }

    @Test
    fun `more than 50 tags are truncated to first 50`() {
        val result = normalizeImpressionTags((1..60).joinToString(",") { "标签$it" })
        val tags = result.split(",")
        assertEquals(50, tags.size)
        assertEquals("标签1", tags.first())
        assertEquals("标签50", tags.last())
    }

    @Test
    fun `garbage separators collapse to blank`() {
        assertEquals("", normalizeImpressionTags(",, ,，"))
    }
}
