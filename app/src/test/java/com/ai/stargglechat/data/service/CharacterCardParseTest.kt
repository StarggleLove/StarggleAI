package com.ai.stargglechat.data.service

import android.content.Context
import com.ai.stargglechat.data.repository.RoleCardRepository
import com.ai.stargglechat.data.repository.RoleCardSceneRepository
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CharacterCardParseTest {

    private val service = CharacterCardService(
        mockk<Context>(relaxed = true),
        mockk<RoleCardRepository>(relaxed = true),
        mockk<RoleCardSceneRepository>(relaxed = true)
    )

    @Test
    fun `parses flat v2 character json`() = runTest {
        val json = """
            {"spec":"chara_card_v2","name":"林夏","description":"角色设定",
             "scenario":"夜晚的咖啡馆","first_mes":"你好呀","creator_notes":"补充规则",
             "system_prompt":"用户认知"}
        """.trimIndent()

        val card = service.parseCharacterCard(json.toByteArray()).getOrThrow()

        assertEquals("林夏", card.roleName)
        assertEquals("角色设定", card.customContent)
        assertEquals("夜晚的咖啡馆", card.dialogueScene)
        assertEquals("你好呀", card.openingLine)
        assertEquals("补充规则", card.specialContentSupplement)
    }

    @Test
    fun `parses nested data json wrapped in fences`() = runTest {
        val json = """
            {"data":{"name":"阿澈","description":"角色设定2","scenario":"车站",
             "first_mes":"嗨","gender":"male","age":"30"}}
        """.trimIndent()

        val card = service.parseCharacterCard(("```json\n$json\n```").toByteArray()).getOrThrow()

        assertEquals("阿澈", card.roleName)
        assertEquals("角色设定2", card.customContent)
        assertEquals("车站", card.dialogueScene)
        assertEquals("male", card.roleSex)
        assertEquals("30", card.roleAge)
    }

    @Test
    fun `rejects content without character json`() = runTest {
        val result = service.parseCharacterCard("这不是角色卡".toByteArray())

        assertTrue(result.isFailure)
    }
}
