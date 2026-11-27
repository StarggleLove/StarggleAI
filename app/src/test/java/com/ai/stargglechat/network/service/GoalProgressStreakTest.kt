package com.ai.stargglechat.network.service

import com.ai.stargglechat.data.repository.UserInfoRepository
import com.ai.stargglechat.network.service.RoomAdventureCallService.DirectorOutlineResult
import com.ai.stargglechat.network.service.RoomAdventureCallService.DirectorPreviewResult
import com.ai.stargglechat.network.service.RoomAdventureCallService.DirectorReviewResult
import io.mockk.mockk
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 验证目标推进轴（2026-09-11 实测归因：舞会邀约连续 8 章未到舞会——邀约→不安试探→夜话→约定→
 * 规则→礼服→体检→视频，准备链无限展开）：
 *
 * 病根：既有节奏门禁全部长在「冲突-张力」轴（step 五段机/高潮落点/结算窗口/deferralGuard 只抓
 * 「前奏/前夕」字面量/noProgressStreak 仅超凡题材），「主角目标事件达成」轴零机制——情感章章章有
 * 新事件+关系型爽点合法结算，settleGap/climaxStreak/deferralCount 判定源全被绕过，step 在 1/2 交替
 * 使 duration 每次归 1 永不达铺垫硬上限。
 *
 * 修复：B 报告新增 goal_anchor（主角核心目标对账，目标未变逐字沿用）+ goal_progress（landed|stalled
 * 回判）两字段；代码计 goalStreak（同一目标连续铺衍轮数）；≥3 轮触发 buildDirectorGoalProgressGuard
 * （A 弧线层/B 本章层）+ 主 LLM 目标落地锚（AgentPromptBuilder，全题材）。
 *
 * 1. [RoomAdventureCallService.nextGoalStreak]：stalled 累加/landed 归 0/换锚归 0/anchor 缺失归 0/
 *    progress 缺失按 stalled（「没说落地=没落地」，防 B 偷懒不回判绕过门禁）/preview 空白归 0
 * 2. [RoomAdventureCallService.buildDirectorGoalProgressGuard]：<3 空串；≥3 强制目标事件本体落地或转折
 * 3. mergeDirectorResults 主分支/空白兜底分支均持久化 goalStreak
 * 4. 字段定义/JSON 模板/终检清单锚点齐备
 */
class GoalProgressStreakTest {

    private val service = RoomAdventureCallService(mockk<UserInfoRepository>(), mockk(relaxed = true))

    // ==================== nextGoalStreak ====================

    @Test
    fun `first stalled round counts one`() {
        val preview = previewWith(anchor = "参加假面舞会", progress = "stalled")
        assertEquals(1, service.nextGoalStreak(preview, null))
    }

    @Test
    fun `stalled streak accumulates`() {
        val preview = previewWith(anchor = "参加假面舞会", progress = "stalled")
        assertEquals(
            3,
            service.nextGoalStreak(preview, """{"goalStreak":2,"goalAnchor":"参加假面舞会"}""")
        )
    }

    @Test
    fun `landed resets streak`() {
        val preview = previewWith(anchor = "参加假面舞会", progress = "landed")
        assertEquals(
            0,
            service.nextGoalStreak(preview, """{"goalStreak":7,"goalAnchor":"参加假面舞会"}""")
        )
    }

    @Test
    fun `landed comparison is case insensitive`() {
        val preview = previewWith(anchor = "参加假面舞会", progress = "LANDED")
        assertEquals(
            0,
            service.nextGoalStreak(preview, """{"goalStreak":7,"goalAnchor":"参加假面舞会"}""")
        )
    }

    @Test
    fun `anchor change resets streak`() {
        // 目标完成/被打破/正式转向后新目标确立 → 重新计数
        val preview = previewWith(anchor = "追查舞会背后的阴谋", progress = "stalled")
        assertEquals(
            0,
            service.nextGoalStreak(preview, """{"goalStreak":5,"goalAnchor":"参加假面舞会"}""")
        )
    }

    @Test
    fun `missing anchor field resets streak`() {
        // legacy 报告/B 失败轮不误累加（与 settleGap 同口径）
        val preview = DirectorPreviewResult(plotPreviewState = """{"step":2,"chapterGoal":"夫妻夜话"}""")
        assertEquals(
            0,
            service.nextGoalStreak(preview, """{"goalStreak":2,"goalAnchor":"参加假面舞会"}""")
        )
    }

    @Test
    fun `missing progress treated as stalled`() {
        // 「没说落地=没落地」——若按缺失归 0，B 偷懒不回判即可永久绕过门禁
        val preview = previewWith(anchor = "参加假面舞会", progress = "")
        assertEquals(
            3,
            service.nextGoalStreak(preview, """{"goalStreak":2,"goalAnchor":"参加假面舞会"}""")
        )
    }

    @Test
    fun `blank preview resets streak`() {
        assertEquals(
            0,
            service.nextGoalStreak(DirectorPreviewResult(plotPreviewState = ""), """{"goalStreak":2}""")
        )
    }

    @Test
    fun `invalid previous state starts from one`() {
        val preview = previewWith(anchor = "参加假面舞会", progress = "stalled")
        assertEquals(1, service.nextGoalStreak(preview, "not-json"))
    }

    @Test
    fun `caps streak at 99`() {
        val preview = previewWith(anchor = "参加假面舞会", progress = "stalled")
        assertEquals(
            99,
            service.nextGoalStreak(preview, """{"goalStreak":99,"goalAnchor":"参加假面舞会"}""")
        )
    }

    // ==================== buildDirectorGoalProgressGuard ====================

    @Test
    fun `guard empty below threshold`() {
        assertEquals("", service.buildDirectorGoalProgressGuard(0, "参加假面舞会"))
        assertEquals("", service.buildDirectorGoalProgressGuard(2, "参加假面舞会"))
    }

    @Test
    fun `director B guard demands event landing at threshold`() {
        val guard = service.buildDirectorGoalProgressGuard(3, "参加假面舞会")
        assertTrue("must render header", guard.contains("目标推进门禁"))
        assertTrue("must carry anchor text", guard.contains("参加假面舞会"))
        assertTrue("must carry streak count", guard.contains("3"))
        assertTrue("must demand event body landing", guard.contains("事件本体"))
        assertTrue("must offer goal-break turn alternative", guard.contains("转折"))
        assertTrue("must forbid prep-chain chapters", guard.contains("禁止再产出同目标的准备链章节"))
        assertTrue("must reject emotional-deepening-as-progress", guard.contains("约定更坚定"))
    }

    @Test
    fun `director A guard demands milestone reordering`() {
        val guard = service.buildDirectorGoalProgressGuard(4, "参加假面舞会", forDirectorA = true)
        assertTrue("must render header", guard.contains("目标推进硬节点"))
        assertTrue("must address arc direction", guard.contains("弧线方向"))
        assertTrue("must demand nearest-node event", guard.contains("最近节点"))
        assertTrue("must forbid prep-chain planning", guard.contains("禁止再规划同目标的准备链章节"))
    }

    @Test
    fun `guard renders without anchor text`() {
        val guard = service.buildDirectorGoalProgressGuard(3, "")
        assertTrue("must still render", guard.contains("目标推进门禁"))
        assertFalse("must not render empty quotes", guard.contains("「」"))
    }

    // ==================== mergeDirectorResults 持久化 goalStreak ====================

    @Test
    fun `merge accumulates goal streak in main path`() {
        val outline = DirectorOutlineResult(chapterTitle = "爱的约定")
        val preview = previewWith(anchor = "参加假面舞会", progress = "stalled")
        val review = DirectorReviewResult(selfCheckJson = null, playerPlan = "")

        val merged = service.mergeDirectorResults(
            outline, preview, review, null,
            """{"step":2,"duration":1,"goalStreak":2,"goalAnchor":"参加假面舞会"}"""
        )

        val state = JSONObject(merged.plotPreviewState)
        assertEquals(3, state.optInt("goalStreak"))
    }

    @Test
    fun `merge resets goal streak in main path when landed`() {
        val outline = DirectorOutlineResult(chapterTitle = "舞会开场")
        val preview = previewWith(anchor = "参加假面舞会", progress = "landed")
        val review = DirectorReviewResult(selfCheckJson = null, playerPlan = "")

        val merged = service.mergeDirectorResults(
            outline, preview, review, null,
            """{"step":4,"duration":3,"goalStreak":2,"goalAnchor":"参加假面舞会"}"""
        )

        assertEquals(0, JSONObject(merged.plotPreviewState).optInt("goalStreak"))
    }

    @Test
    fun `merge resets goal streak in fallback path when preview blank`() {
        val outline = DirectorOutlineResult(chapterTitle = "夜色渐深")
        val preview = DirectorPreviewResult(plotPreviewState = "")
        val review = DirectorReviewResult(selfCheckJson = null, playerPlan = "")

        val merged = service.mergeDirectorResults(
            outline, preview, review, null,
            """{"step":2,"duration":1,"goalStreak":2,"goalAnchor":"参加假面舞会"}"""
        )

        assertEquals(
            "fallback path must reset goalStreak (失败轮不误累加)",
            0, JSONObject(merged.plotPreviewState).optInt("goalStreak")
        )
    }

    // ==================== parseDirectorPreviewResponse 接线 ====================

    @Test
    fun `parse maps goal fields into state with camelCase rekey`() {
        val content = """
            {"plot_preview":{"step":1,"chapter_title":"邀约","chapter_goal":"收到假面舞会邀约",
            "goal_anchor":"参加假面舞会","goal_progress":"stalled"}}
        """.trimIndent()
        val response = JSONObject().put(
            "choices", org.json.JSONArray().put(JSONObject().put("message", JSONObject().put("content", content)))
        )

        val result = service.parseDirectorPreviewResponse(response)

        val state = JSONObject(result.plotPreviewState)
        assertEquals("参加假面舞会", state.optString("goalAnchor"))
        assertEquals("stalled", state.optString("goalProgress"))
    }

    @Test
    fun `parse tolerates camelCase goal fields`() {
        // 兼容模型把整份 JSON 规范化成 camelCase（同 satisfyingType 先例）
        val content = """
            {"plot_preview":{"step":1,"chapter_title":"邀约","goalAnchor":"参加假面舞会","goalProgress":"landed"}}
        """.trimIndent()
        val response = JSONObject().put(
            "choices", org.json.JSONArray().put(JSONObject().put("message", JSONObject().put("content", content)))
        )

        val result = service.parseDirectorPreviewResponse(response)

        val state = JSONObject(result.plotPreviewState)
        assertEquals("参加假面舞会", state.optString("goalAnchor"))
        assertEquals("landed", state.optString("goalProgress"))
    }

    // ==================== 提示词锚点 ====================

    @Test
    fun `field definitions carry goal anchor contract`() {
        val defs = service.buildDirectorFieldDefinitions()
        assertTrue("must define goal_anchor", defs.contains("goal_anchor"))
        assertTrue("must define goal_progress", defs.contains("goal_progress"))
        assertTrue("must demand verbatim reuse for accumulation", defs.contains("逐字沿用"))
        assertTrue("must define landed strictly", defs.contains("事件本体"))
        assertTrue("must forbid prep-as-landed", defs.contains("禁止把准备进度虚报成 landed"))
    }

    @Test
    fun `json template carries goal fields`() {
        val template = service.buildDirectorPreviewJsonTemplate()
        assertTrue(template.contains("\"goal_anchor\""))
        assertTrue(template.contains("\"goal_progress\""))
        assertTrue(template.contains("逐字沿用"))
    }

    @Test
    fun `final checklist carries goal progress compliance`() {
        val checklist = service.buildDirectorFinalChecklist()
        assertTrue(checklist.contains("目标推进合规"))
        assertTrue(checklist.contains("逐字沿用"))
        assertTrue(checklist.contains("事件未发生就是 stalled"))
    }

    @Test
    fun `highlight definition prioritizes goal advancement`() {
        val defs = service.buildDirectorFieldDefinitions()
        assertTrue("highlight must prioritize goal advancement", defs.contains("目标推进优先"))
        assertTrue(
            "highlight must reject goal-unrelated streak",
            defs.contains("连续多轮与主角核心目标无关的情感增温/日常互动高光不合格")
        )
    }

    @Test
    fun `arc direction rules carry goal milestone rule`() {
        val rules = service.buildArcDirectionRules("4-6")
        assertTrue(rules.contains("目标落地里程碑"))
        assertTrue(rules.contains("第3轮 node_intent"))
        assertTrue(rules.contains("goalStreak"))
    }

    // ==================== 成果事件化 + 即兴小高潮言情化 ====================

    @Test
    fun `harvest definition demands event-form achievements`() {
        // 2026-09-11 成果事件化：「约定更坚定」式状态词无法兑现为正文场景，也是 goal_progress
        // 虚报的源头——收获须事件化（谁×做了什么×得到什么）
        val defs = service.buildDirectorFieldDefinitions()
        assertTrue(defs.contains("成果事件化"))
        assertTrue(defs.contains("禁止状态描述"))
        assertTrue(defs.contains("「约定更坚定」「感情更深」式状态词不合格"))
        val checklist = service.buildDirectorFinalChecklist()
        assertTrue("checklist item 15 must demand event-form harvest", checklist.contains("收获须事件化"))
    }

    @Test
    fun `improvised mini-climax has modern genre equivalents`() {
        // 2026-09-11 即兴小高潮言情化：原示例全为超凡向（境界/技艺/奇遇天降），言情侧无载体定义
        val rhythm = service.buildDirectorChapterRhythmRule()
        assertTrue(rhythm.contains("现代/言情等价"))
        assertTrue(rhythm.contains("高浓度情绪生活即小高潮载体"))
        val arcRules = service.buildArcDirectionRules("4-6")
        assertTrue(arcRules.contains("目标事件里程碑"))
    }

    // ==================== helpers ====================

    private fun previewWith(anchor: String, progress: String): DirectorPreviewResult {
        val state = JSONObject().apply {
            put("step", 2)
            if (anchor.isNotBlank()) put("goalAnchor", anchor)
            if (progress.isNotBlank()) put("goalProgress", progress)
        }
        return DirectorPreviewResult(plotPreviewState = state.toString())
    }
}
