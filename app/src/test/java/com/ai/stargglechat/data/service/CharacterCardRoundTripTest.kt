package com.ai.stargglechat.data.service

import com.ai.stargglechat.data.local.entity.LorebookEntryEntity
import com.ai.stargglechat.data.local.entity.RoleCardEntity
import com.ai.stargglechat.data.local.entity.RoleCardSceneEntity
import io.mockk.mockk
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 导出（嵌套 V2）→ 导入 的无损往返：新增 V2/V3 字段与世界书条目不得丢失。
 */
class CharacterCardRoundTripTest {

    private val service = CharacterCardService(
        mockk(relaxed = true),
        mockk(relaxed = true),
        mockk(relaxed = true)
    )

    private fun role() = RoleCardEntity(
        roleId = "r1",
        userId = "u1",
        roleName = "林夏",
        roleSex = "女",
        roleAge = "24",
        roleHeadImg = "",
        customContent = "角色设定正文",
        dialogueScene = "场景",
        openingLine = "开场",
        userPerception = "感知",
        sceneType = "private",
        specialContentSupplement = "补充",
        personality = "冷静",
        mesExample = "<START>\n示例",
        postHistoryInstructions = "末尾指令"
    )

    private fun scene(greetings: String? = null) = RoleCardSceneEntity(
        sceneId = "s1",
        userId = "u1",
        roleId = "r1",
        dialogueScene = "场景副本",
        openingLine = "场景开场",
        alternateGreetings = greetings
    )

    private fun entries() = listOf(
        LorebookEntryEntity(
            entryId = "e1", lorebookId = "b1", userId = "u1",
            keys = "北境", secondaryKeys = "雪", content = "北境常年积雪",
            insertionOrder = 50, priority = 3,
            selective = true, caseSensitive = true, position = "after_char", comment = "地理"
        ),
        LorebookEntryEntity(
            entryId = "e2", lorebookId = "b1", userId = "u1",
            keys = "龙", content = "龙裔血脉", constant = true
        )
    )

    @Test
    fun `export wraps fields in nested data object`() {
        val root = service.convertToCharacterData(role(), scene())
        assertEquals("chara_card_v2", root.optString("spec"))
        assertEquals("2.0", root.optString("spec_version"))
        val data = root.optJSONObject("data")
        assertEquals("林夏", data?.optString("name"))
        assertEquals("冷静", data?.optString("personality"))
    }

    @Test
    fun `round trip preserves personality mes example and post history`() {
        val exported = service.convertToCharacterData(role(), scene())
        val (re, _) = service.convertFromCharacterData(exported, "u1")
        assertEquals("冷静", re.personality)
        assertEquals("<START>\n示例", re.mesExample)
        assertEquals("末尾指令", re.postHistoryInstructions)
    }

    @Test
    fun `round trip preserves alternate greetings`() {
        val greetings = JSONArray().put("路线甲").put("路线乙").toString()
        val exported = service.convertToCharacterData(role(), scene(greetings))
        val (_, extras) = service.convertFromCharacterData(exported, "u1")
        assertEquals(listOf("路线甲", "路线乙"), extras.alternateGreetings)
        val greetingsAgain = exported.optJSONObject("data")!!.optJSONArray("alternate_greetings")
        assertEquals(2, greetingsAgain?.length())
    }

    @Test
    fun `round trip preserves lorebook entries`() {
        val exported = service.convertToCharacterData(role(), scene(), entries())
        val (_, extras) = service.convertFromCharacterData(exported, "u1")
        val book = extras.lorebook!!
        assertEquals(2, book.entries.size)
        val first = book.entries.first { it.keys == "北境" }
        assertEquals("雪", first.secondaryKeys)
        assertEquals("北境常年积雪", first.content)
        assertEquals(50, first.insertionOrder)
        assertEquals(3, first.priority)
        assertTrue(first.selective)
        assertTrue(first.caseSensitive)
        assertEquals("after_char", first.position)
        assertEquals("地理", first.comment)
        assertTrue(book.entries.first { it.keys == "龙" }.constant)
    }

    @Test
    fun `export entries use object keyed form`() {
        val exported = service.convertToCharacterData(role(), scene(), entries())
        val entriesJson = exported.optJSONObject("data")!!
            .optJSONObject("character_book")!!
            .opt("entries")
        assertTrue(entriesJson is JSONObject)
        assertEquals(2, (entriesJson as JSONObject).length())
    }
}
