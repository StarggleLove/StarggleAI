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
 * 验证「题材核心纠偏门禁」链路：
 * 1. [RoomAdventureCallService.nextDeductionRound]：B 报告以解密推理为剧情核心（章节名/目标命中解密标记）
 *    → 计数累加，主轴回归冒险行动 → 归 0
 * 2. [RoomAdventureCallService.buildDirectorDeductionGuard]：连续 ≥2 轮解密核心 → 强制本章切换主轴回题材核心
 * 3. [RoomAdventureCallService.mergeDirectorResults] 持久化 deductionRound
 *
 * 背景：实测超凡冒险题材连续三章以硬核线索推理为核心（探查解密接力），无实力提升/无外部压力/无精彩冒险。
 * 与备战门禁同口径：判定来源 = B 的 chapterName/chapterGoal；误判代价 = 提前一轮纠偏，可接受。
 */
class DirectorDeductionGuardTest {

    private val service = RoomAdventureCallService(mockk<UserInfoRepository>(), mockk(relaxed = true))

    // ==================== nextDeductionRound ====================

    @Test
    fun `deduction round increments when report is deduction core`() {
        val round1 = DirectorPreviewResult(
            plotPreviewState = """{"step":2,"duration":1,"chapterName":"遗迹探查·破解石门谜题"}"""
        )
        val round2 = DirectorPreviewResult(
            plotPreviewState = """{"step":2,"duration":2,"chapterGoal":"破译密文寻找线索"}"""
        )
        assertEquals(1, service.nextDeductionRound(round1, null))
        assertEquals(2, service.nextDeductionRound(round2, """{"deductionRound":1}"""))
    }

    @Test
    fun `deduction round flags goal and name sources`() {
        val goalHit = DirectorPreviewResult(
            plotPreviewState = """{"step":2,"duration":1,"chapterGoal":"推理出幕后黑手的身份"}"""
        )
        val nameHit = DirectorPreviewResult(
            plotPreviewState = """{"step":2,"duration":1,"chapterName":"静修推理解谜"}"""
        )
        assertTrue("chapterGoal 命中解密标记", service.isDeductionRoundPreview(goalHit))
        assertTrue("chapterName 命中解谜标记", service.isDeductionRoundPreview(nameHit))
    }

    @Test
    fun `deduction round does not flag adventure action chapters`() {
        val battle = DirectorPreviewResult(
            plotPreviewState = """{"step":4,"duration":1,"chapterName":"守墓强敌"}"""
        )
        val exploration = DirectorPreviewResult(
            plotPreviewState = """{"step":2,"duration":1,"chapterName":"深入幽暗秘境","chapterGoal":"探查秘境寻找灵物"}"""
        )
        assertFalse("战斗章不判解密", service.isDeductionRoundPreview(battle))
        assertFalse("纯探索/探查（无解密词）不判解密——探秘寻宝是冒险合法形态", service.isDeductionRoundPreview(exploration))
    }

    @Test
    fun `deduction round resets when report returns to adventure core`() {
        assertEquals(
            0, service.nextDeductionRound(
                DirectorPreviewResult(plotPreviewState = """{"step":4,"duration":1,"chapterName":"强敌死战"}"""),
                """{"deductionRound":2}"""
            )
        )
        assertEquals(0, service.nextDeductionRound(DirectorPreviewResult(plotPreviewState = ""), """{"deductionRound":2}"""))
        assertEquals(0, service.nextDeductionRound(DirectorPreviewResult(plotPreviewState = ""), null))
    }

    @Test
    fun `deduction round tolerates invalid previous state`() {
        val deduction = DirectorPreviewResult(plotPreviewState = """{"step":2,"duration":1,"chapterName":"解密古卷"}""")
        assertEquals(1, service.nextDeductionRound(deduction, "not-json"))
        assertEquals(1, service.nextDeductionRound(deduction, """{"deductionRound":-5}"""))
        assertEquals(100, service.nextDeductionRound(deduction, """{"deductionRound":999}"""))
    }

    // ==================== buildDirectorDeductionGuard ====================

    @Test
    fun `deduction guard empty when below threshold`() {
        assertEquals("prevDeductionRound=0 → empty guard", "", service.buildDirectorDeductionGuard(0))
        assertEquals("prevDeductionRound=1 → empty guard（连续2轮才强制）", "", service.buildDirectorDeductionGuard(1))
    }

    @Test
    fun `deduction guard escalates danger and cost instead of banning exploration`() {
        val guard = service.buildDirectorDeductionGuard(2)

        assertTrue("must start with newline to separate from prev prompt section", guard.startsWith("\n"))
        // 2026-08-30 弱化：从「题材核心纠偏/解密一律消失」改为「探查代价结算」——探查合法但须升级危险与代价
        assertTrue("must render 探查代价结算 header", guard.contains("探查代价结算门禁"))
        assertTrue("continued exploration must land a real collision", guard.contains("本轮探查必须落地实质碰撞"))
        assertTrue("must forbid risk-free deduction filler", guard.contains("无险解密水文") || guard.contains("原地解密水文"))
        assertTrue("findings referenced as facts only when axis switches", guard.contains("已确认的事实"))
        assertTrue("overreach settles by real power gap with pursuer", guard.contains("按真实实力差距结算"))
        assertTrue("must keep escape path per 麻烦 rule", guard.contains("预留脱困或反杀出路"))
        assertTrue("clue gain alone is not a round reward", guard.contains("本身作为轮次收获"))
        assertFalse("must not license deduction as side-line", guard.contains("辅线"))
        assertFalse("must not license deduction as companion element", guard.contains("伴随元素"))
    }

    @Test
    fun `deduction guard renders accumulated rounds`() {
        val guard = service.buildDirectorDeductionGuard(3)
        assertTrue("must reference accumulated deduction rounds", guard.contains("已连续 3 轮"))
    }

    // ==================== mergeDirectorResults 持久化 deductionRound ====================

    @Test
    fun `merge persists accumulated deductionRound when B report is deduction core`() {
        val outline = DirectorOutlineResult(chapterTitle = "遗迹探查")
        val preview = DirectorPreviewResult(
            plotPreviewState = """{"step":2,"duration":1,"chapterName":"破解石门谜题"}"""
        )
        val review = DirectorReviewResult(selfCheckJson = null, playerPlan = "")

        val merged = service.mergeDirectorResults(
            outline, preview, review, null, """{"step":2,"duration":1,"deductionRound":1}"""
        )

        val state = JSONObject(merged.plotPreviewState)
        assertEquals("deduction round accumulated across rounds", 2, state.getInt("deductionRound"))
    }

    @Test
    fun `merge resets deductionRound when B report returns to adventure`() {
        val outline = DirectorOutlineResult(chapterTitle = "守墓强敌")
        val preview = DirectorPreviewResult(
            plotPreviewState = """{"step":4,"duration":1,"chapterName":"强敌死战"}"""
        )
        val review = DirectorReviewResult(selfCheckJson = null, playerPlan = "")

        val merged = service.mergeDirectorResults(
            outline, preview, review, null, """{"step":2,"duration":3,"deductionRound":2}"""
        )

        val state = JSONObject(merged.plotPreviewState)
        assertEquals("adventure core resets deduction counter", 0, state.getInt("deductionRound"))
    }

    @Test
    fun `merge seeds deductionRound in fallback path when preview blank`() {
        val outline = DirectorOutlineResult(chapterTitle = "遗迹探查")
        val preview = DirectorPreviewResult(plotPreviewState = "")
        val review = DirectorReviewResult(selfCheckJson = null, playerPlan = "")

        val merged = service.mergeDirectorResults(
            outline, preview, review, null, """{"step":2,"duration":1,"deductionRound":1}"""
        )

        val state = JSONObject(merged.plotPreviewState)
        assertTrue("fallback path must also carry deductionRound", state.has("deductionRound"))
        assertEquals("B 空白无解密标记可判 → 归 0", 0, state.getInt("deductionRound"))
    }
}
