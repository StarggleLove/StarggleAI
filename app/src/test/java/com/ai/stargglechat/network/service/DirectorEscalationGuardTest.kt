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
 * 验证「避战升级令」链路（2026-09-06 避战升级机制）：
 * 1. [RoomAdventureCallService.nextEscalateStreak]：B 回判 collision_status=avoided → 累加（封顶3），
 *    landed → 归 0，na/缺失/报告空白 → 保持原值（失败轮不改变避战事实存续）
 * 2. [RoomAdventureCallService.buildDirectorEscalationGuard]：streak≥1 注入避战升级令，≥2 追加最后窗口
 * 3. mergeDirectorResults 主分支/空白兜底分支均持久化 escalateStreak（兜底分支保持原值，不归 0）
 *
 * 背景：2026-09-05 实测——B 层规划了肢体冲突（演武场碾压/血夜伏杀）但主 LLM 渲染层系统性化解
 * （嘴炮避战/导师解围/旁置成尸体消息）。用户裁决：避战本身合法（实力差+庇护在场时嘴炮合理），
 * 缺的是「避过的代价」——连续避战后本章必须引入不可回避的升级危机（势力碰撞波及/意外强制卷入）。
 */
class DirectorEscalationGuardTest {

    private val service = RoomAdventureCallService(mockk<UserInfoRepository>(), mockk(relaxed = true))

    // ==================== nextEscalateStreak ====================

    @Test
    fun `streak increments when collision judged avoided`() {
        assertEquals(1, service.nextEscalateStreak(preview("avoided"), null))
        assertEquals(2, service.nextEscalateStreak(preview("avoided"), """{"escalateStreak":1}"""))
    }

    @Test
    fun `streak resets when collision judged landed`() {
        assertEquals(0, service.nextEscalateStreak(preview("landed"), """{"escalateStreak":2}"""))
    }

    @Test
    fun `streak carries over on na or unknown judgement`() {
        assertEquals(2, service.nextEscalateStreak(preview("na"), """{"escalateStreak":2}"""))
        assertEquals(2, service.nextEscalateStreak(preview(""), """{"escalateStreak":2}"""))
        assertEquals(2, service.nextEscalateStreak(preview("gibberish"), """{"escalateStreak":2}"""))
    }

    @Test
    fun `streak carries over when preview blank`() {
        // 与 settleGap 等失败轮归 0 的口径刻意不同：B 失败轮不改变「上轮避战未结算」的存续
        assertEquals(
            2,
            service.nextEscalateStreak(DirectorPreviewResult(plotPreviewState = ""), """{"escalateStreak":2}""")
        )
    }

    @Test
    fun `streak caps at three`() {
        assertEquals(3, service.nextEscalateStreak(preview("avoided"), """{"escalateStreak":3}"""))
        assertEquals(3, service.nextEscalateStreak(preview("avoided"), """{"escalateStreak":99}"""))
    }

    @Test
    fun `streak tolerates invalid previous state`() {
        assertEquals(1, service.nextEscalateStreak(preview("avoided"), "not-json"))
    }

    private fun preview(status: String): DirectorPreviewResult {
        val state =
            if (status.isBlank()) """{"step":2,"duration":1}"""
            else """{"step":2,"duration":1,"collisionStatus":"$status"}"""
        return DirectorPreviewResult(plotPreviewState = state)
    }

    // ==================== buildDirectorEscalationGuard ====================

    @Test
    fun `escalation guard empty when no streak`() {
        assertEquals("prevEscalateStreak=0 → empty hint", "", service.buildDirectorEscalationGuard(0))
    }

    @Test
    fun `escalation guard forces unavoidable crisis`() {
        val guard = service.buildDirectorEscalationGuard(1)

        assertTrue("must render 升级令 header", guard.contains("避战升级令"))
        assertTrue("must forbid same-scale avoidable standoff", guard.contains("禁止再安排同强度的可回避对抗"))
        assertTrue("must offer macro faction escalation", guard.contains("宏观升级"))
        assertTrue("must offer micro accident escalation", guard.contains("微观强制"))
        assertTrue("must anchor crisis on protagonist", guard.contains("落点必须在主角身上"))
        assertTrue("must forbid background-news style events", guard.contains("禁止写成远处新闻式背景事件"))
        assertFalse("must not render last-window at streak 1", guard.contains("最后窗口"))
    }

    @Test
    fun `escalation guard renders last window at streak two`() {
        val guard = service.buildDirectorEscalationGuard(2)

        assertTrue("must render last-window", guard.contains("最后窗口"))
        assertTrue("must require real blood or loss", guard.contains("真实见血或造成真实损失"))
    }

    // ==================== mergeDirectorResults 持久化 escalateStreak ====================

    @Test
    fun `merge persists escalated streak from collision judgement`() {
        val outline = DirectorOutlineResult(chapterTitle = "妖族夜袭")
        val preview = DirectorPreviewResult(plotPreviewState = """{"step":3,"duration":1,"collisionStatus":"avoided"}""")
        val review = DirectorReviewResult(selfCheckJson = null, playerPlan = "")

        val merged = service.mergeDirectorResults(
            outline, preview, review, null, """{"step":2,"duration":1,"escalateStreak":1}"""
        )

        val state = JSONObject(merged.plotPreviewState)
        assertEquals("avoided accumulates streak", 2, state.getInt("escalateStreak"))
    }

    @Test
    fun `merge keeps streak in fallback path when preview blank`() {
        val outline = DirectorOutlineResult(chapterTitle = "妖族夜袭")
        val preview = DirectorPreviewResult(plotPreviewState = "")
        val review = DirectorReviewResult(selfCheckJson = null, playerPlan = "")

        val merged = service.mergeDirectorResults(
            outline, preview, review, null, """{"step":2,"duration":1,"escalateStreak":2}"""
        )

        val state = JSONObject(merged.plotPreviewState)
        assertTrue("fallback path must carry escalateStreak", state.has("escalateStreak"))
        // B 空白无可判 → 保持原值（与 deferralCount 归 0 口径不同，见 nextEscalateStreak doc）
        assertEquals(2, state.getInt("escalateStreak"))
    }

    // ==================== 常驻规则 / 终检 / compact 预警行锚点 ====================

    @Test
    fun `standing escalation rule anchored in guidance mandatory rules`() {
        val rules = service.buildGuidanceMandatoryRules()

        assertTrue("must carry standing 避战升级 clause", rules.contains("避战升级"))
        assertTrue("must reference collision_status judgement", rules.contains("collision_status"))
    }

    @Test
    fun `final checklist requires honest collision judgement`() {
        val checklist = service.buildDirectorFinalChecklist()

        assertTrue("checklist must demand honest collision_status", checklist.contains("collision_status 须对照"))
    }

    @Test
    fun `compact renders collision warning when streak positive`() {
        val compact = service.buildPrevDirectorCompact("""{"step":2,"duration":1,"escalateStreak":2}""")

        assertTrue("must render collision warning", compact.contains("上轮碰撞落地预警"))
        assertTrue("must render accumulated rounds", compact.contains("已连续 2 轮实质碰撞未落地"))
    }

    @Test
    fun `compact omits collision warning when streak zero`() {
        val compact = service.buildPrevDirectorCompact("""{"step":2,"duration":1,"escalateStreak":0}""")

        assertFalse("must not render collision warning", compact.contains("上轮碰撞落地预警"))
    }
}
