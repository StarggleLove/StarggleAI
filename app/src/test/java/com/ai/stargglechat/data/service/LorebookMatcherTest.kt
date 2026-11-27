package com.ai.stargglechat.data.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 世界书条目匹配语义（选择/排序/预算）的纯逻辑单测。
 */
class LorebookMatcherTest {

    private fun entry(
        id: String = "e1",
        keys: List<String> = emptyList(),
        secondaryKeys: List<String> = emptyList(),
        content: String = "内容",
        enabled: Boolean = true,
        insertionOrder: Int = 100,
        priority: Int = 10,
        constant: Boolean = false,
        selective: Boolean = false,
        caseSensitive: Boolean = false
    ) = LorebookEntryData(
        entryId = id,
        keys = keys,
        secondaryKeys = secondaryKeys,
        content = content,
        enabled = enabled,
        insertionOrder = insertionOrder,
        priority = priority,
        constant = constant,
        selective = selective,
        caseSensitive = caseSensitive,
        position = "before_char"
    )

    @Test
    fun `constant entry activates without keyword hit`() {
        val selected = LorebookMatcher.select(
            listOf(entry(constant = true, content = "世界观基线")),
            scanText = "毫无关联的文本"
        )
        assertEquals(1, selected.size)
    }

    @Test
    fun `primary key substring match is case insensitive by default`() {
        val selected = LorebookMatcher.select(
            listOf(entry(keys = listOf("dragon"))),
            scanText = "A mighty Dragon appears"
        )
        assertEquals(1, selected.size)
    }

    @Test
    fun `case sensitive entry rejects mismatched case`() {
        val selected = LorebookMatcher.select(
            listOf(entry(keys = listOf("Dragon"), caseSensitive = true)),
            scanText = "a small dragon appears"
        )
        assertTrue(selected.isEmpty())
    }

    @Test
    fun `selective entry requires secondary key co occurrence`() {
        val selectiveOnly = LorebookMatcher.select(
            listOf(entry(keys = listOf("剑"), secondaryKeys = listOf("火"), selective = true)),
            scanText = "他拔出了剑"
        )
        assertTrue(selectiveOnly.isEmpty())

        val bothHit = LorebookMatcher.select(
            listOf(entry(keys = listOf("剑"), secondaryKeys = listOf("火"), selective = true)),
            scanText = "他拔出剑，剑身燃起火焰"
        )
        assertEquals(1, bothHit.size)
    }

    @Test
    fun `disabled entries never match`() {
        val selected = LorebookMatcher.select(
            listOf(entry(keys = listOf("剑"), enabled = false), entry(keys = listOf("剑"), constant = true, enabled = false)),
            scanText = "剑"
        )
        assertTrue(selected.isEmpty())
    }

    @Test
    fun `entries ordered by priority desc then insertion order asc`() {
        val selected = LorebookMatcher.select(
            listOf(
                entry(id = "low", keys = listOf("剑"), priority = 1, insertionOrder = 1),
                entry(id = "high-late", keys = listOf("剑"), priority = 5, insertionOrder = 9),
                entry(id = "high-early", keys = listOf("剑"), priority = 5, insertionOrder = 2)
            ),
            scanText = "剑"
        )
        assertEquals(listOf("high-early", "high-late", "low"), selected.map { it.entryId })
    }

    @Test
    fun `char budget drops entries that do not fit and keeps smaller ones`() {
        val selected = LorebookMatcher.select(
            listOf(
                entry(id = "big", keys = listOf("剑"), content = "x".repeat(90)),
                entry(id = "small", keys = listOf("剑"), content = "y".repeat(9))
            ),
            scanText = "剑",
            charBudget = 20
        )
        assertEquals(listOf("small"), selected.map { it.entryId })
    }

    @Test
    fun `cjk keyword matches by substring`() {
        val selected = LorebookMatcher.select(
            listOf(entry(keys = listOf("青岚山脉"))),
            scanText = "他们启程前往青岚山脉的深处"
        )
        assertEquals(1, selected.size)
    }

    @Test
    fun `entry without keys and not constant never matches`() {
        val selected = LorebookMatcher.select(
            listOf(entry(keys = emptyList())),
            scanText = "任意文本"
        )
        assertTrue(selected.isEmpty())
    }

    @Test
    fun `render block wraps entries in lorebook tag and returns empty when none`() {
        assertEquals("", LorebookMatcher.renderBlock(emptyList()))
        val block = LorebookMatcher.renderBlock(listOf(entry(content = "  北境常年积雪  ")))
        assertEquals("<lorebook>\n北境常年积雪\n</lorebook>", block)
    }
}
