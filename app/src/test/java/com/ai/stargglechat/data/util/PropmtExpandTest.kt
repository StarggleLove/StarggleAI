package com.ai.stargglechat.data.util

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PropmtExpandTest {

    @Test
    fun `listed placeholders expand to real prompts`() {
        val expanded = Propmt.expandTags(
            "<core_list>\n<user_top_propmt>\n<user_active_propmt>\n" +
                "<user_core_propmt>\n<core_propmt_deepseek>"
        )

        assertTrue(expanded.contains("你是梦魇"))
        assertTrue(expanded.contains("用户指令：参考特殊指导中的用户偏好内容"))
        assertTrue(expanded.contains("角色表达需要贴合人设"))
        assertFalse(expanded.contains("<core_list>"))
        assertFalse(expanded.contains("<user_top_propmt>"))
        assertFalse(expanded.contains("<user_active_propmt>"))
        assertFalse(expanded.contains("<user_core_propmt>"))
        assertFalse(expanded.contains("<core_propmt_deepseek>"))
    }

    @Test
    fun `core propmt open and close use different templates`() {
        val expanded = Propmt.expandTags("<core_propmt>\n</core_propmt>")

        assertTrue(expanded.contains("##角色行为规则"))
        assertTrue(expanded.contains("## 陈词滥调优化 [P2]"))
    }

    @Test
    fun `role core closing tag is stripped but opening tag is preserved like the gateway`() {
        val expanded = Propmt.expandTags("<role_core_propmt>body</role_core_propmt>")

        assertTrue(expanded.startsWith("<role_core_propmt>"))
        assertFalse(expanded.contains("</role_core_propmt>"))
    }

    @Test
    fun `empty templates become empty string`() {
        assertEquals("a", Propmt.expandTags("a<super_core_propmt>"))
        assertEquals("", Propmt.expandTags("<user_active_propmt>"))
        assertEquals("", Propmt.expandTags("<core_propmt_deepseek>"))
    }

    @Test
    fun `expansion is idempotent`() {
        val once = Propmt.expandTags("<core_list><user_top_propmt>")
        assertEquals(once, Propmt.expandTags(once))
    }

    @Test
    fun `plain text without markers is returned unchanged`() {
        val text = "普通剧情文本，不含占位符。"
        assertEquals(text, Propmt.expandTags(text))
    }

    @Test
    fun `messages array contents are expanded`() {
        val messages = JSONArray()
            .put(JSONObject().put("role", "system").put("content", "<core_list>"))
            .put(JSONObject().put("role", "user").put("content", "<user_top_propmt>"))

        Propmt.expandInMessages(messages)

        assertFalse(messages.getJSONObject(0).getString("content").contains("<core_list>"))
        assertTrue(messages.getJSONObject(0).getString("content").contains("你是梦魇"))
        assertFalse(messages.getJSONObject(1).getString("content").contains("<user_top_propmt>"))
    }

    @Test
    fun `request body expands messages and top-level strings`() {
        val body = JSONObject()
            .put("messages", JSONArray().put(JSONObject().put("role", "user").put("content", "<user_core_propmt>")))
            .put("system", "<user_top_propmt>")

        Propmt.expandInRequestBody(body)

        assertFalse(body.getJSONArray("messages").getJSONObject(0).getString("content").contains("<user_core_propmt>"))
        assertFalse(body.getString("system").contains("<user_top_propmt>"))
        assertTrue(body.getString("system").contains("用户指令"))
    }
}
