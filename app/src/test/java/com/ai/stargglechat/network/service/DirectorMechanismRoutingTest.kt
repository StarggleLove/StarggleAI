package com.ai.stargglechat.network.service

import com.ai.stargglechat.data.repository.UserInfoRepository
import io.mockk.mockk
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 验证 A→B 机制开关（mechanism_flags）解析链路（B 按需注入的第一个路由模块：信息差执行）：
 * - [RoomAdventureCallService.parseDirectorOutlineResponse]：解析 mechanism_flags 数组
 * - 缺失/空数组/解析失败 → [RoomAdventureCallService.DirectorOutlineResult.mechanismFlags] 为空
 *   → B 侧 fail-open 照旧注入（仿世界设定按需供材先例：缺失降级兜底，不因开关丢规则）
 *
 * 背景：2026-09-06 B 瘦身第一步——常驻规则改 A 机制开关按需注入，本测试钉住解析与 fail-open 语义。
 */
class DirectorMechanismRoutingTest {

    private val service = RoomAdventureCallService(mockk<UserInfoRepository>(), mockk(relaxed = true))

    @Test
    fun `parse extracts info_gap mechanism flag`() {
        val response = outlineResponse(mechanismFlags = listOf("info_gap"))

        val result = service.parseDirectorOutlineResponse(response)

        assertEquals("mechanism_flags carried", listOf("info_gap"), result.mechanismFlags)
    }

    @Test
    fun `parse filters blank flag entries`() {
        val response = outlineResponse(mechanismFlags = listOf("info_gap", "", "  "))

        val result = service.parseDirectorOutlineResponse(response)

        assertEquals("blank entries dropped", listOf("info_gap"), result.mechanismFlags)
    }

    @Test
    fun `absent mechanism_flags defaults to empty fail-open`() {
        val result = service.parseDirectorOutlineResponse(outlineResponse())

        assertTrue("absent flags → empty → B fail-open injects as before", result.mechanismFlags.isEmpty())
    }

    @Test
    fun `unknown flag values are carried not dropped`() {
        // 白名单过滤在 B 侧注入点做（只认 info_gap），解析层透传——未来新增机制不改解析层
        val response = outlineResponse(mechanismFlags = listOf("info_gap", "future_module"))

        val result = service.parseDirectorOutlineResponse(response)

        assertEquals(2, result.mechanismFlags.size)
    }

    /** 导演弧线方向 LLM 输出层响应（含可选 mechanism_flags） */
    private fun outlineResponse(mechanismFlags: List<String> = emptyList()): JSONObject {
        val content = JSONObject().apply {
            put("chapter_title", "血洗北山")
            put("plot_direction", "弧线方向正文")
            put("first_node", "北山断崖对峙")
            if (mechanismFlags.isNotEmpty()) put("mechanism_flags", JSONArray(mechanismFlags))
        }
        return JSONObject().apply {
            put("choices", JSONArray().apply {
                put(JSONObject().apply {
                    put("message", JSONObject().apply { put("content", content.toString()) })
                })
            })
        }
    }
}
