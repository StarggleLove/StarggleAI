package com.ai.stargglechat.data.service

import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * V2/V3 角色卡新字段（personality / mes_example / post_history_instructions /
 * alternate_greetings / character_book）的解析映射单测。
 */
class CharacterCardV2FieldMappingTest {

    private val service = CharacterCardService(
        mockk(relaxed = true),
        mockk(relaxed = true),
        mockk(relaxed = true)
    )

    @Test
    fun `parses v2 personality mes example and post history`() = runTest {
        val json = """
            {"spec":"chara_card_v2","data":{"name":"林夏","description":"设定",
            "personality":"冷静而克制",
            "mes_example":"<START>\n{{user}}: 你好\n{{char}}: 嗯。",
            "post_history_instructions":"保持中文回复"}}
        """.trimIndent()
        val card = service.parseCharacterCard(json.toByteArray()).getOrThrow()
        assertEquals("冷静而克制", card.personality)
        assertTrue(card.mesExample!!.contains("<START>"))
        assertEquals("保持中文回复", card.postHistoryInstructions)
    }

    @Test
    fun `parses alternate greetings list`() = runTest {
        val json = """{"data":{"name":"林夏","first_mes":"开场","alternate_greetings":["路线甲","路线乙"]}}"""
        val card = service.parseCharacterCard(json.toByteArray()).getOrThrow()
        assertEquals(listOf("路线甲", "路线乙"), card.alternateGreetings)
    }

    @Test
    fun `parses character book under data node with object entries`() = runTest {
        val book = JSONObject().apply {
            put("name", "北境设定")
            put("entries", JSONObject().apply {
                put("0", JSONObject().apply {
                    put("keys", JSONArray().put("北境"))
                    put("content", "北境常年积雪")
                    put("enabled", true)
                })
            })
        }
        val json = JSONObject().apply {
            put("data", JSONObject().apply { put("name", "林夏"); put("character_book", book) })
        }.toString()
        val card = service.parseCharacterCard(json.toByteArray()).getOrThrow()
        assertEquals("北境设定", card.lorebook?.name)
        assertEquals(1, card.lorebook?.entries?.size)
        assertEquals("北境", card.lorebook?.entries?.first()?.keys)
        assertEquals("北境常年积雪", card.lorebook?.entries?.first()?.content)
        assertTrue(card.lorebook?.entries?.first()?.enabled == true)
    }

    @Test
    fun `parses character book at root node for v1 flat card`() = runTest {
        val book = JSONObject().apply {
            put("entries", JSONObject().apply {
                put("0", JSONObject().apply { put("keys", JSONArray().put("龙")); put("content", "龙裔血脉") })
            })
        }
        val json = JSONObject().apply {
            put("name", "林夏")
            put("character_book", book)
        }.toString()
        val card = service.parseCharacterCard(json.toByteArray()).getOrThrow()
        assertEquals(1, card.lorebook?.entries?.size)
        assertEquals("龙裔血脉", card.lorebook?.entries?.first()?.content)
    }

    @Test
    fun `parses entries as array form`() {
        val book = JSONObject().apply {
            put("entries", JSONArray().apply {
                put(JSONObject().apply { put("keys", JSONArray().put("剑")); put("content", "c1") })
                put(JSONObject().apply { put("keys", JSONArray().put("盾")); put("content", "c2") })
            })
        }
        val payload = service.parseCharacterBook(book)
        assertEquals(2, payload.entries.size)
        assertEquals("c1", payload.entries[0].content)
    }

    @Test
    fun `tolerates string boolean entry flags`() {
        val book = JSONObject().apply {
            put("entries", JSONObject().apply {
                put("0", JSONObject().apply {
                    put("keys", "a,b")
                    put("content", "c")
                    put("enabled", "true")
                    put("constant", "1")
                    put("case_sensitive", 0)
                })
            })
        }
        val entry = service.parseCharacterBook(book).entries.first()
        assertTrue(entry.enabled)
        assertTrue(entry.constant)
        assertFalse(entry.caseSensitive)
        assertEquals("a,b", entry.keys)
    }

    @Test
    fun `position falls back to before_char on unknown value`() {
        val book = JSONObject().apply {
            put("entries", JSONArray().put(JSONObject().apply {
                put("keys", JSONArray().put("k")); put("content", "c"); put("position", "at_depth")
            }))
        }
        assertEquals("before_char", service.parseCharacterBook(book).entries.first().position)
    }

    @Test
    fun `resolveCardJson prefers ccv3 chunk over chara`() {
        val chunks = mapOf(
            "chara" to """{"data":{"name":"v2角色"}}""",
            "ccv3" to """{"data":{"name":"v3角色"}}"""
        )
        val resolved = JSONObject(service.resolveCardJson(chunks)!!)
        assertEquals("v3角色", resolved.optJSONObject("data")?.optString("name"))
    }

    @Test
    fun `resolveCardJson falls back to chara when ccv3 absent`() {
        val chunks = mapOf("chara" to """{"data":{"name":"v2角色"}}""")
        val resolved = JSONObject(service.resolveCardJson(chunks)!!)
        assertEquals("v2角色", resolved.optJSONObject("data")?.optString("name"))
    }
}
