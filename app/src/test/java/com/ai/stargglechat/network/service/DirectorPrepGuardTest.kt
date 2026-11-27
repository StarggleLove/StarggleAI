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
 * 验证「约定备战硬上限门禁」链路：
 * 1. [RoomAdventureCallService.nextPrepRound]：B 报告仍处约定前备战（章节名/目标命中备战标记）→ 计数累加，进入约定事件 → 归 0
 * 2. [RoomAdventureCallService.buildDirectorPrepGuard]：prevPrepRound≥2 时强制本轮进入约定事件
 * 3. [RoomAdventureCallService.mergeDirectorResults] 持久化 prepRound（来源=B 的 chapterName/chapterGoal）
 *
 * 背景：实测 log 中导演把「下周六聚会」拆成「六日倒计时/试衣/群聊/私聊」逐日章节，
 * 每轮预告一天一天往后写、节奏失控。「按天时间计划跳跃」单位（年）以下约定硬上限：
 * 备战最多2轮、第三轮必须进入约定事件——计数由代码侧累计（LLM 自数会漂移，见倒计时六天→九天），
 * 门禁在第三轮生成前强制进入。
 */
class DirectorPrepGuardTest {

    private val service = RoomAdventureCallService(mockk<UserInfoRepository>(), mockk(relaxed = true))

    // ==================== nextPrepRound ====================

    @Test
    fun `prep round increments when report is countdown prep`() {
        val prep1 = DirectorPreviewResult(
            plotPreviewState = """{"step":2,"duration":1,"chapterName":"试衣诱惑·六日倒计时"}"""
        )
        val prep2 = DirectorPreviewResult(
            plotPreviewState = """{"step":2,"duration":2,"chapterGoal":"为三日后的交易做准备"}"""
        )
        assertEquals(1, service.nextPrepRound(prep1, null))
        assertEquals(2, service.nextPrepRound(prep2, """{"prepRound":1}"""))
    }

    @Test
    fun `prep round flags goal and name sources`() {
        val goalHit = DirectorPreviewResult(
            plotPreviewState = """{"step":2,"duration":1,"chapterGoal":"备战一个月后的生死战"}"""
        )
        val nameHit = DirectorPreviewResult(
            plotPreviewState = """{"step":2,"duration":1,"chapterName":"静修·三日倒计时"}"""
        )
        assertTrue("chapterGoal 命中备战标记", service.isPrepRoundPreview(goalHit))
        assertTrue("chapterName 命中倒计时标记", service.isPrepRoundPreview(nameHit))
    }

    @Test
    fun `prep round does not flag real event or generic text`() {
        val realEvent = DirectorPreviewResult(
            plotPreviewState = """{"step":4,"duration":1,"chapterName":"生死战"}"""
        )
        val generic = DirectorPreviewResult(
            plotPreviewState = """{"step":2,"duration":1,"chapterName":"宗门晨练","chapterGoal":"稳固基础"}"""
        )
        assertFalse("约定事件本体不判备战", service.isPrepRoundPreview(realEvent))
        assertFalse("无备战标记不判备战", service.isPrepRoundPreview(generic))
    }

    @Test
    fun `prep round resets when report reaches appointment`() {
        assertEquals(
            0, service.nextPrepRound(
                DirectorPreviewResult(plotPreviewState = """{"step":4,"duration":1,"chapterName":"生死战"}"""),
                """{"prepRound":2}"""
            )
        )
        assertEquals(0, service.nextPrepRound(DirectorPreviewResult(plotPreviewState = ""), """{"prepRound":2}"""))
        assertEquals(0, service.nextPrepRound(DirectorPreviewResult(plotPreviewState = ""), null))
    }

    @Test
    fun `prep round tolerates invalid previous state`() {
        val prep = DirectorPreviewResult(plotPreviewState = """{"step":2,"duration":1,"chapterName":"备战"}""")
        assertEquals(1, service.nextPrepRound(prep, "not-json"))
        assertEquals(1, service.nextPrepRound(prep, """{"prepRound":-5}"""))
        assertEquals(100, service.nextPrepRound(prep, """{"prepRound":999}"""))
    }

    // ==================== buildDirectorPrepGuard ====================

    @Test
    fun `prep guard empty when below cap`() {
        assertEquals("prevPrepRound=0 → empty hint", "", service.buildDirectorPrepGuard(0))
        assertEquals("prevPrepRound=1 → empty hint（第3轮才强制）", "", service.buildDirectorPrepGuard(1))
    }

    @Test
    fun `prep guard forces current round into appointment`() {
        val guard = service.buildDirectorPrepGuard(2)

        assertTrue("must start with newline to separate from prev prompt section", guard.startsWith("\n"))
        assertTrue("must render 备战硬上限 header", guard.contains("约定备战硬上限"))
        assertTrue("must force this round into appointment", guard.contains("必须进入约定事件本体"))
        assertTrue("must forbid countdown ending", guard.contains("禁止再以倒计时"))
        assertTrue("must reference the 第三轮 hard cap", guard.contains("第三轮硬上限"))
    }

    @Test
    fun `prep guard renders accumulated rounds`() {
        val guard = service.buildDirectorPrepGuard(3)
        assertTrue("must reference accumulated prep rounds", guard.contains("已连续 3 轮"))
    }

    // ==================== mergeDirectorResults 持久化 prepRound ====================

    @Test
    fun `merge persists accumulated prepRound when B report is countdown prep`() {
        val outline = DirectorOutlineResult(chapterTitle = "下周六聚会")
        val preview = DirectorPreviewResult(
            plotPreviewState = """{"step":2,"duration":1,"chapterName":"试衣·六日倒计时"}"""
        )
        val review = DirectorReviewResult(selfCheckJson = null, playerPlan = "")

        val merged = service.mergeDirectorResults(
            outline, preview, review, null, """{"step":2,"duration":1,"prepRound":1}"""
        )

        val state = JSONObject(merged.plotPreviewState)
        assertEquals("prep round accumulated across rounds", 2, state.getInt("prepRound"))
    }

    @Test
    fun `merge resets prepRound when B report reaches appointment`() {
        val outline = DirectorOutlineResult(chapterTitle = "生死战")
        val preview = DirectorPreviewResult(
            plotPreviewState = """{"step":4,"duration":1,"chapterName":"生死战"}"""
        )
        val review = DirectorReviewResult(selfCheckJson = null, playerPlan = "")

        val merged = service.mergeDirectorResults(
            outline, preview, review, null, """{"step":2,"duration":3,"prepRound":2}"""
        )

        val state = JSONObject(merged.plotPreviewState)
        assertEquals("real appointment resets prep counter", 0, state.getInt("prepRound"))
    }

    @Test
    fun `merge seeds prepRound in fallback path when preview blank`() {
        val outline = DirectorOutlineResult(chapterTitle = "下周六聚会")
        val preview = DirectorPreviewResult(plotPreviewState = "")
        val review = DirectorReviewResult(selfCheckJson = null, playerPlan = "")

        val merged = service.mergeDirectorResults(
            outline, preview, review, null, """{"step":2,"duration":1,"prepRound":1}"""
        )

        val state = JSONObject(merged.plotPreviewState)
        assertTrue("fallback path must also carry prepRound", state.has("prepRound"))
        assertEquals("B 空白无备战标记可判 → 归 0", 0, state.getInt("prepRound"))
    }
}
