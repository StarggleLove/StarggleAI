// app/src/test/java/com/ai/stargglechat/data/util/RoleStateSchemaTest.kt
package com.ai.stargglechat.data.util

import com.ai.stargglechat.data.local.entity.RoleCardEntity
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 角色实时状态 schema 纯逻辑：
 * - 初值来自角色卡静态字段（角色名为只读锚点）
 * - patch 解析白名单：禁改 roleName、忽略未知键/非字符串、超长截断、空串=清空
 * - toJson 固定字段顺序保证 old/new 比较稳定
 * - renderForPrompt 跳过空字段与 roleName，总长受限
 */
class RoleStateSchemaTest {

    private val roleCard = RoleCardEntity(
        roleId = "r1", userId = "u1", roleName = "侠客",
        roleSex = "男", roleAge = "25", roleHeadImg = "",
        customContent = "江湖剑客", personality = "沉稳"
    )

    @Test
    fun `initial fields come from role card static fields`() {
        val fields = RoleStateSchema.initialFields(roleCard)
        assertEquals("侠客", fields[RoleStateSchema.KEY_ROLE_NAME])
        assertEquals("江湖剑客", fields["coreProfile"])
        assertEquals("沉稳", fields["temperament"])
    }

    @Test
    fun `parsePatch accepts wrapped patch object`() {
        val patch = RoleStateSchema.parsePatch(
            """{"patch":{"locationAction":"在崖边持剑而立","physicalState":"左肩轻伤"}}"""
        )
        assertEquals("在崖边持剑而立", patch["locationAction"])
        assertEquals("左肩轻伤", patch["physicalState"])
    }

    @Test
    fun `parsePatch accepts flat object and ignores unknown keys and roleName`() {
        val patch = RoleStateSchema.parsePatch(
            """{"locationAction":"在崖边","roleName":"改名","unknownKey":"x","unknown2":123}"""
        )
        assertEquals(mapOf("locationAction" to "在崖边"), patch)
    }

    @Test
    fun `parsePatch ignores non string values and keeps empty string as clear signal`() {
        val patch = RoleStateSchema.parsePatch("""{"inventory":"","physicalState":123,"relationship":true}""")
        assertEquals(mapOf("inventory" to ""), patch)
    }

    @Test
    fun `parsePatch truncates values to field max length`() {
        val long = "长".repeat(200)
        val patch = RoleStateSchema.parsePatch("""{"currentName":"$long"}""")
        val max = RoleStateSchema.FIELDS.first { it.key == "currentName" }.maxChars
        assertEquals(max, patch["currentName"]?.length)
    }

    @Test
    fun `parsePatch handles invalid or empty input safely`() {
        assertTrue(RoleStateSchema.parsePatch(null).isEmpty())
        assertTrue(RoleStateSchema.parsePatch("").isEmpty())
        assertTrue(RoleStateSchema.parsePatch("没有 JSON").isEmpty())
        assertTrue(RoleStateSchema.parsePatch("{broken json").isEmpty())
        assertTrue(RoleStateSchema.parsePatch("{}").isEmpty())
    }

    @Test
    fun `applyPatch merges immutably and empty value clears field`() {
        val current = mapOf(
            RoleStateSchema.KEY_ROLE_NAME to "侠客",
            "locationAction" to "客栈",
            "inventory" to "长剑"
        )
        val next = RoleStateSchema.applyPatch(
            current,
            mapOf("locationAction" to "崖边", "inventory" to "")
        )
        assertEquals("崖边", next["locationAction"])
        assertFalse(next.containsKey("inventory"))
        assertEquals("侠客", next[RoleStateSchema.KEY_ROLE_NAME])
        // 原 map 不被修改
        assertEquals("客栈", current["locationAction"])
        assertEquals("长剑", current["inventory"])
    }

    @Test
    fun `applyPatch ignores non patchable keys from arbitrary input`() {
        val next = RoleStateSchema.applyPatch(
            mapOf(RoleStateSchema.KEY_ROLE_NAME to "侠客"),
            mapOf(RoleStateSchema.KEY_ROLE_NAME to "篡改", "bogus" to "x")
        )
        assertEquals("侠客", next[RoleStateSchema.KEY_ROLE_NAME])
        assertFalse(next.containsKey("bogus"))
    }

    @Test
    fun `toJson is stable and ordered by schema fields`() {
        val fields = mapOf(
            "locationAction" to "崖边",
            RoleStateSchema.KEY_ROLE_NAME to "侠客",
            "coreProfile" to "江湖剑客"
        )
        val json1 = RoleStateSchema.toJson(fields)
        val json2 = RoleStateSchema.toJson(LinkedHashMap(fields).apply { clear(); putAll(fields.toList().reversed().toMap()) })
        assertEquals(json1, json2)
        val obj = JSONObject(json1)
        assertEquals("侠客", obj.getString("roleName"))
        assertEquals("崖边", obj.getString("locationAction"))
        assertFalse(obj.has("inventory"))
    }

    @Test
    fun `decode skips blanks and unknown keys`() {
        val decoded = RoleStateSchema.decode("""{"roleName":"侠客","locationAction":"崖边","inventory":"","bogus":"x"}""")
        assertEquals(mapOf("roleName" to "侠客", "locationAction" to "崖边"), decoded)
        assertTrue(RoleStateSchema.decode("not json").isEmpty())
        assertTrue(RoleStateSchema.decode(null).isEmpty())
    }

    @Test
    fun `renderForPrompt skips blank fields and role name`() {
        val text = RoleStateSchema.renderForPrompt(
            mapOf(
                RoleStateSchema.KEY_ROLE_NAME to "侠客",
                "locationAction" to "崖边持剑",
                "inventory" to "长剑",
                "physicalState" to ""
            )
        )
        assertTrue(text.contains("所在位置与动作：崖边持剑"))
        assertTrue(text.contains("持有物品：长剑"))
        assertFalse(text.contains("角色名"))
        assertFalse(text.contains("身心状态"))
    }

    @Test
    fun `renderForPrompt returns empty for empty fields`() {
        assertEquals("", RoleStateSchema.renderForPrompt(emptyMap()))
        assertEquals("", RoleStateSchema.renderForPrompt(mapOf(RoleStateSchema.KEY_ROLE_NAME to "侠客")))
    }

    @Test
    fun `renderForPrompt caps total length`() {
        val fields = mapOf(
            "coreProfile" to "长".repeat(120),
            "identityTags" to "长".repeat(60),
            "temperament" to "长".repeat(60),
            "physicalState" to "长".repeat(60),
            "inventory" to "长".repeat(80),
            "locationAction" to "长".repeat(60),
            "impressionOfUser" to "长".repeat(80),
            "relationship" to "长".repeat(60)
        )
        val text = RoleStateSchema.renderForPrompt(fields)
        assertTrue(text.length <= RoleStateSchema.MAX_INJECT_CHARS + 1)
        assertTrue(text.endsWith("…"))
    }
}
