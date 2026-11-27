package com.ai.stargglechat.network.service

import io.mockk.mockk
import com.ai.stargglechat.data.repository.UserInfoRepository
import org.json.JSONException
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 验证宽松 JSON 提取（LLM 响应容错）：
 * - 2026-09-08 实测 deepseek-v4-flash 无视「只输出JSON」指令，用 ```json 围栏包裹响应，
 *   裸 JSONObject() 抛异常导致导演A/B/NPC对账/副本生成整次调用产物被丢弃
 * - [RoomAdventureCallService.parseJsonLenient]：原文直解 → 剥围栏 → 提取最外层 {...} 三级策略
 */
class ParseJsonLenientTest {

    private val service = RoomAdventureCallService(mockk<UserInfoRepository>(), mockk(relaxed = true))

    @Test
    fun `plain json parses via fast path`() {
        val raw = "{\"step\":3,\"chapter_title\":\"巷战见血\"}"
        val json = service.parseJsonLenient(raw)
        assertEquals(3, json.optInt("step"))
        assertEquals("巷战见血", json.optString("chapter_title"))
    }

    @Test
    fun `json fenced with language marker is stripped`() {
        val raw = "```json\n{\"plot_preview\":{\"step\":3}}\n```"
        val json = service.parseJsonLenient(raw)
        assertNotNull(json.optJSONObject("plot_preview"))
        assertEquals(3, json.optJSONObject("plot_preview")!!.optInt("step"))
    }

    @Test
    fun `json fenced without language marker is stripped`() {
        val raw = "```\n{\"dungeon\":{\"title\":\"野牛镇围杀\"}}\n```"
        val json = service.parseJsonLenient(raw)
        assertEquals("野牛镇围杀", json.optJSONObject("dungeon")!!.optString("title"))
    }

    @Test
    fun `json wrapped in leading prose is extracted`() {
        val raw = "以下是解析结果：\n{\"step\":2,\"duration\":1}\n以上。"
        val json = service.parseJsonLenient(raw)
        assertEquals(2, json.optInt("step"))
        assertEquals(1, json.optInt("duration"))
    }

    @Test
    fun `fenced json with trailing whitespace and crlf parses`() {
        val raw = "```json\r\n{\"ok\":true}\r\n```\r\n"
        val json = service.parseJsonLenient(raw)
        assertTrue(json.optBoolean("ok"))
    }

    @Test
    fun `garbage input still throws for caller catch fallbacks`() {
        val ex = try {
            service.parseJsonLenient("这不是JSON")
            null
        } catch (e: JSONException) {
            e
        }
        assertNotNull("非JSON输入必须抛异常（调用方 catch 兜底依赖）", ex)
    }

    @Test
    fun `blank input throws for caller catch fallbacks`() {
        val ex = try {
            service.parseJsonLenient("   ")
            null
        } catch (e: JSONException) {
            e
        }
        assertNotNull("空白输入必须抛异常", ex)
    }

    @Test
    fun `nested braces survive outer extraction`() {
        val raw = "结果：{\"a\":{\"b\":{\"c\":1}},\"d\":2}（完）"
        val json = service.parseJsonLenient(raw)
        assertEquals(1, json.optJSONObject("a")!!.optJSONObject("b")!!.optInt("c"))
        assertEquals(2, json.optInt("d"))
    }
}
