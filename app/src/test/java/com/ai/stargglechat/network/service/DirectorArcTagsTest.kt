package com.ai.stargglechat.network.service

import com.ai.stargglechat.data.repository.UserInfoRepository
import com.ai.stargglechat.network.service.RoomAdventureCallService.DirectorOutlineResult
import com.ai.stargglechat.network.service.RoomAdventureCallService.DirectorPreviewResult
import com.ai.stargglechat.network.service.RoomAdventureCallService.DirectorReviewResult
import io.mockk.mockk
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 验证弧线剧情标签（arc_tags，2026-09-08 剧情核心/爽点主张）全链路：
 * 1. [RoomAdventureCallService.parseDirectorOutlineResponse]：解析 arc_tags，缺失/非法 → 空串（fail-open）
 * 2. [RoomAdventureCallService.buildDirectorArcTagRule]：菜单注入 + 组合覆盖蓄势/兑现口径 +
 *    非强制逐标签分类 + 当前弧线标签/近期已用条件渲染（首轮无上轮数据不注入）
 * 3. [RoomAdventureCallService.buildDirectorArcTagsSection]：空返回 ""（fail-open）；
 *    非空含使用口径（禁章内强兑/机制优先）
 * 4. [RoomAdventureCallService.buildDirectorFinalChecklist]：第 19 条条件适用（软锚起步）
 * 5. mergeDirectorResults 主分支/B空白兜底分支均持久化 arcTags/arcTagHistory
 */
class DirectorArcTagsTest {

    private val service = RoomAdventureCallService(mockk<UserInfoRepository>(), mockk(relaxed = true))

    // ==================== parseDirectorOutlineResponse ====================

    @Test
    fun `parses arc_tags from outline response`() {
        val content = JSONObject().put("arc_tags", "扮猪吃虎、人前显圣").put("chapter_title", "摊牌")
        val response = wrapInChoices(content)
        assertEquals("扮猪吃虎、人前显圣", service.parseDirectorOutlineResponse(response).arcTags)
    }

    @Test
    fun `arc_tags missing falls back to empty`() {
        val content = JSONObject().put("chapter_title", "摊牌")
        val response = wrapInChoices(content)
        assertEquals("", service.parseDirectorOutlineResponse(response).arcTags)
    }

    @Test
    fun `invalid response yields default empty arc tags`() {
        assertEquals("", service.parseDirectorOutlineResponse(JSONObject("{}")).arcTags)
    }

    // ==================== buildDirectorArcTagRule（A 选签规则） ====================

    @Test
    fun `rule carries menu and combination guidance`() {
        val rule = service.buildDirectorArcTagRule("", emptyList(), "玄幻")
        assertTrue("section header", rule.contains("弧线剧情标签"))
        assertTrue("menu injected (supernatural pool)", rule.contains("杀人夺宝"))
        assertTrue("pair must cover buildup and payoff", rule.contains("蓄势"))
        assertTrue(rule.contains("兑现"))
        assertTrue("classification not mandatory (同型组合合格)", rule.contains("非强制分类"))
        assertTrue("arc-level not per-round", rule.contains("弧线级主张"))
        assertTrue("output format documented", rule.contains("arc_tags"))
        assertFalse("no prev-tags line on first round", rule.contains("当前弧线标签："))
        assertFalse("no used-tags line on first round", rule.contains("近期已用标签："))
    }

    @Test
    fun `rule renders prev tags and used history when present`() {
        val rule = service.buildDirectorArcTagRule(
            prevArcTags = "扮猪吃虎、人前显圣",
            usedArcTags = listOf("明珠蒙尘", "慧眼识珠"),
            tagList = "都市,言情"
        )
        assertTrue("prev tags rendered", rule.contains("当前弧线标签：扮猪吃虎、人前显圣"))
        assertTrue("used history rendered", rule.contains("近期已用标签：明珠蒙尘、慧眼识珠"))
        assertTrue("modern pool menu for modern tagList", rule.contains("追妻火葬场"))
    }

    // ==================== buildDirectorArcTagsSection（B 用签注入节） ====================

    @Test
    fun `section empty when tags blank`() {
        assertEquals("", service.buildDirectorArcTagsSection(null))
        assertEquals("", service.buildDirectorArcTagsSection(""))
        assertEquals("", service.buildDirectorArcTagsSection("   "))
    }

    @Test
    fun `section carries usage rules when tags present`() {
        val section = service.buildDirectorArcTagsSection("扮猪吃虎、人前显圣")
        assertTrue(section.contains("标签：扮猪吃虎、人前显圣"))
        assertTrue("advance not force-complete within chapter", section.contains("禁止章内强兑"))
        assertTrue("mechanism priority over tags", section.contains("机制优先"))
        assertTrue("result claim not choreography", section.contains("结果主张"))
    }

    // ==================== buildDirectorFinalChecklist（软锚起步） ====================

    @Test
    fun `checklist carries conditional arc tag item`() {
        val checklist = service.buildDirectorFinalChecklist()
        assertTrue("item 19 present", checklist.contains("弧线剧情标签"))
        assertTrue("conditional applicability wording (软锚)", checklist.contains("仅注入「弧线剧情标签」时适用"))
        assertTrue("only fully-unrelated fails", checklist.contains("完全无关"))
    }

    // ==================== mergeDirectorResults 持久化 arcTags ====================

    @Test
    fun `merge rotates arc tags in main path`() {
        val outline = DirectorOutlineResult(chapterTitle = "摊牌", arcTags = "扮猪吃虎、人前显圣")
        val preview = DirectorPreviewResult(plotPreviewState = """{"step":2,"duration":1}""")
        val merged = service.mergeDirectorResults(
            outline, preview, DirectorReviewResult(), null,
            """{"step":1,"duration":1,"arcTags":"旧1、旧2","arcTagHistory":["旧3"]}"""
        )
        val state = JSONObject(merged.plotPreviewState)
        assertEquals("扮猪吃虎、人前显圣", state.optString("arcTags"))
        val history = state.optJSONArray("arcTagHistory")
        assertEquals("旧1", history?.optString(0))
        assertEquals("旧2", history?.optString(1))
        assertEquals("旧3", history?.optString(2))
    }

    @Test
    fun `merge keeps arc tags when unchanged in main path`() {
        val outline = DirectorOutlineResult(chapterTitle = "推进", arcTags = "扮猪吃虎、人前显圣")
        val preview = DirectorPreviewResult(plotPreviewState = """{"step":2,"duration":2}""")
        val merged = service.mergeDirectorResults(
            outline, preview, DirectorReviewResult(), null,
            """{"step":2,"duration":1,"arcTags":"扮猪吃虎、人前显圣","arcTagHistory":["旧1"]}"""
        )
        val state = JSONObject(merged.plotPreviewState)
        assertEquals("扮猪吃虎、人前显圣", state.optString("arcTags"))
        assertEquals("旧1", state.optJSONArray("arcTagHistory")?.optString(0))
    }

    @Test
    fun `merge writes arc tags in fallback path when preview blank`() {
        val outline = DirectorOutlineResult(chapterTitle = "摊牌", arcTags = "新1、新2")
        val merged = service.mergeDirectorResults(
            outline, DirectorPreviewResult(plotPreviewState = ""), DirectorReviewResult(), null,
            """{"step":1,"duration":1,"arcTags":"旧1、旧2"}"""
        )
        val state = JSONObject(merged.plotPreviewState)
        assertEquals("A-level product written even when B blank", "新1、新2", state.optString("arcTags"))
        assertEquals("旧1", state.optJSONArray("arcTagHistory")?.optString(0))
        assertEquals("旧2", state.optJSONArray("arcTagHistory")?.optString(1))
    }

    private fun wrapInChoices(content: JSONObject): JSONObject =
        JSONObject().put("choices", JSONArray().put(JSONObject().put("message", JSONObject().put("content", content.toString()))))
}
