package com.ai.stargglechat.network.service

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 失败重跑导演链（Phase 4r，2026-09-09 门禁收紧）单元测试。
 *
 * 背景：上一轮后台链未交付导演B（B 无内容/链异常死亡/上一轮isError未启动链）时，
 * 主LLM执行前同步重跑 A→B（[RoomAdventureCallService.extractRetryDirector]，与
 * 首轮前置链 [RoomAdventureCallService.extractFirstTurnDirector] 同构）。A 可用性口径
 * 两链共用 [RoomAdventureCallService.isOutlineUsableForPreview]：弧线首节点或弧线方向
 * 任一非空即继续跑B（B 硬依赖 A 的 8 个输出字段，A 全空跑 B 必空转）。
 * 产物经 [RoomAdventureCallService.stripForeshadowingDirectives] 剥伏笔下发字段
 * （剥离/透传细则另见 FirstTurnDirectorTest）。
 */
class RetryDirectorPlanGateTest {

    @Test
    fun `首节点非空即视为A可用`() {
        val outline = RoomAdventureCallService.DirectorOutlineResult(firstNode = "林轩初入青云宗，遭外门执事刁难")
        assertTrue(
            "B 依赖的弧线首节点在 → 可跑B",
            RoomAdventureCallService.isOutlineUsableForPreview(outline)
        )
    }

    @Test
    fun `弧线方向非空且首节点为空也视为A可用`() {
        val outline = RoomAdventureCallService.DirectorOutlineResult(chapterPreview = "主角拜入宗门，卷入内门资源之争")
        assertTrue(
            "口径与旧版 firstNode/chapterPreview 双判一致：任一非空即可",
            RoomAdventureCallService.isOutlineUsableForPreview(outline)
        )
    }

    @Test
    fun `A全空产出不可用跳过B`() {
        assertFalse(
            "LLM 失败兜底的默认空产出 → 跳过B，调用方判定重跑失败终止本轮",
            RoomAdventureCallService.isOutlineUsableForPreview(RoomAdventureCallService.DirectorOutlineResult())
        )
    }

    @Test
    fun `重跑产物剥伏笔下发字段`() {
        val preview = JSONObject().apply {
            put("step", 2)
            put("chapterGoal", "重整旗鼓")
            put("foreshadowingSet", JSONArray().put(JSONObject().put("keyword", "断剑")))
            put("foreshadowingRecycle", JSONArray().put(JSONObject().put("keyword", "师仇")))
        }.toString()

        val stripped = JSONObject(RoomAdventureCallService.stripForeshadowingDirectives(preview))

        assertEquals("非伏笔字段保留", "重整旗鼓", stripped.optString("chapterGoal"))
        assertEquals("foreshadowingSet 已剥除", false, stripped.has("foreshadowingSet"))
        assertEquals("foreshadowingRecycle 已剥除", false, stripped.has("foreshadowingRecycle"))
    }
}
