package com.ai.stargglechat.network.service

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 首轮前置导演（2026-09-06）单元测试。
 *
 * 背景：首轮主 LLM 回复前以「开场白=round 0 的 AI 回复」预跑导演 A+B，产出首轮剧情指导
 * （含 world_brief）——旁白正文的世界资料全靠它（世界设定两节已从主LLM prompt 移除，2026-09-11）。
 * 产物仅在内存中喂给首轮主 LLM 不落库——伏笔下发字段必须剥除（伏笔唯一下发通道=Phase 6.5
 * 正式链，前置产物渲染伏笔指令会导致正文执行埋设却无 DB 登记、下轮断线）。
 */
class FirstTurnDirectorTest {

    @Test
    fun `剥离伏笔下发字段`() {
        val input = JSONObject().apply {
            put("step", 2)
            put("chapterName", "初入山门")
            put("worldBrief", "青云宗外门，练气初窥")
            put("foreshadowingSet", org.json.JSONArray().put(JSONObject().put("keyword", "玉佩")))
            put("foreshadowingRecycle", org.json.JSONArray().put(JSONObject().put("keyword", "旧约")))
        }.toString()

        val stripped = RoomAdventureCallService.stripForeshadowingDirectives(input)
        val obj = JSONObject(stripped)

        assertTrue("非伏笔字段保留", obj.has("step") && obj.has("chapterName") && obj.has("worldBrief"))
        assertEquals("foreshadowingSet 已剥除", false, obj.has("foreshadowingSet"))
        assertEquals("foreshadowingRecycle 已剥除", false, obj.has("foreshadowingRecycle"))
    }

    @Test
    fun `无伏笔字段的指导原样保留各字段`() {
        val input = JSONObject().apply {
            put("step", 3)
            put("highlightMoment", "藏锋一剑")
            put("chapterGoal", "通过入门试炼")
        }.toString()

        val obj = JSONObject(RoomAdventureCallService.stripForeshadowingDirectives(input))

        assertEquals(3, obj.optInt("step"))
        assertEquals("藏锋一剑", obj.optString("highlightMoment"))
        assertEquals("通过入门试炼", obj.optString("chapterGoal"))
    }

    @Test
    fun `坏JSON原样透传`() {
        val broken = "not-a-json{"
        assertEquals("渲染层自有容错，此处不吞不抛", broken, RoomAdventureCallService.stripForeshadowingDirectives(broken))
    }

    @Test
    fun `空串与空白透传`() {
        assertEquals("", RoomAdventureCallService.stripForeshadowingDirectives(""))
        assertEquals("   ", RoomAdventureCallService.stripForeshadowingDirectives("   "))
    }
}
