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
 * 验证「前奏/前夕拖延续章门禁」链路：
 * 1. [RoomAdventureCallService.nextDeferralCount]：B 本章章节名为临界铺垫 → 计数累加，进入实质事件 → 归 0
 * 2. [RoomAdventureCallService.buildDirectorDeferralGuard]：prevDeferralCount≥1 时强制本章进入目标高潮事件
 * 3. [RoomAdventureCallService.mergeDirectorResults] 持久化 deferralCount（来源=B 的 chapterName）
 *
 * 背景：实测 log 中连续多轮产出「买裙/试衣/群聊/私聊」铺垫，派对（目标高潮）连续两轮
 * 以「派对前夕/派对前奏」收尾——每次都是前奏，高潮永不到达。A 不再产出逐章细纲后，
 * 判定来源迁移到 B 的章节名（B 是本章导演），门禁强制下一轮本章直接进入目标高潮事件。
 */
class DirectorDeferralGuardTest {

    private val service = RoomAdventureCallService(mockk<UserInfoRepository>(), mockk(relaxed = true))

    // ==================== nextDeferralCount ====================

    @Test
    fun `deferral count increments when chapter name is prelude`() {
        assertEquals(1, service.nextDeferralCount("派对前奏", null))
        assertEquals(2, service.nextDeferralCount("派对前奏", """{"deferralCount":1}"""))
        assertEquals(3, service.nextDeferralCount("决战前夕", """{"deferralCount":2}"""))
    }

    @Test
    fun `deferral count does not flag climax-imminent names`() {
        // 刻意不收「在即/将至」——「决战在即」既可是高潮临近也可是兑现章名，误判会误伤合法高潮章
        assertEquals(0, service.nextDeferralCount("决战在即", """{"deferralCount":1}"""))
        assertEquals(0, service.nextDeferralCount("突破将至", """{"deferralCount":2}"""))
    }

    @Test
    fun `deferral count resets when chapter name is real event`() {
        assertEquals(0, service.nextDeferralCount("初尝禁果", """{"deferralCount":2}"""))
        assertEquals(0, service.nextDeferralCount("", """{"deferralCount":2}"""))
        assertEquals(0, service.nextDeferralCount("", null))
    }

    @Test
    fun `deferral count tolerates invalid previous state`() {
        assertEquals(1, service.nextDeferralCount("派对前奏", "not-json"))
        assertEquals(1, service.nextDeferralCount("派对前奏", """{"deferralCount":-5}"""))
        assertEquals(100, service.nextDeferralCount("派对前奏", """{"deferralCount":999}"""))
    }

    // ==================== buildDirectorDeferralGuard ====================

    @Test
    fun `deferral guard empty when no deferral`() {
        assertEquals("prevDeferralCount=0 → empty hint", "", service.buildDirectorDeferralGuard(0))
    }

    @Test
    fun `deferral guard forces current chapter into climax event`() {
        val guard = service.buildDirectorDeferralGuard(1)

        assertTrue("must start with newline to separate from prev prompt section", guard.startsWith("\n"))
        assertTrue("must render 拖延续章门禁 header", guard.contains("前奏/前夕拖延续章门禁"))
        assertTrue("must force this chapter into climax", guard.contains("本章**必须直接进入目标高潮事件**"))
        assertTrue("must forbid another prelude ending", guard.contains("禁止再次以"))
        assertTrue("must forbid re-deferring", guard.contains("禁止再次推迟"))
        assertFalse("must NOT reference per-chapter outline", guard.contains("第1-2章"))
    }

    @Test
    fun `deferral guard renders accumulated rounds`() {
        val guard = service.buildDirectorDeferralGuard(3)
        assertTrue("must reference accumulated deferral rounds", guard.contains("已连续 3 轮未兑现"))
    }

    // ==================== mergeDirectorResults 持久化 deferralCount ====================

    @Test
    fun `merge persists accumulated deferralCount when B chapter name defers`() {
        val outline = DirectorOutlineResult(chapterTitle = "琴儿派对初体验")
        val preview = DirectorPreviewResult(plotPreviewState = """{"step":2,"duration":1,"chapterName":"派对前奏","content":"指导正文"}""")
        val review = DirectorReviewResult(selfCheckJson = null, playerPlan = "")

        val merged = service.mergeDirectorResults(outline, preview, review, null, """{"step":2,"duration":1,"deferralCount":1}""")

        val state = JSONObject(merged.plotPreviewState)
        assertEquals("deferral accumulated across rounds from B chapter name", 2, state.getInt("deferralCount"))
    }

    @Test
    fun `merge resets deferralCount when B chapter name reaches real event`() {
        val outline = DirectorOutlineResult(chapterTitle = "派对初体验")
        val preview = DirectorPreviewResult(plotPreviewState = """{"step":4,"duration":1,"chapterName":"初尝禁果","content":"高潮"}""")
        val review = DirectorReviewResult(selfCheckJson = null, playerPlan = "")

        val merged = service.mergeDirectorResults(outline, preview, review, null, """{"step":2,"duration":3,"deferralCount":2}""")

        val state = JSONObject(merged.plotPreviewState)
        assertEquals("real event resets deferral counter", 0, state.getInt("deferralCount"))
    }

    @Test
    fun `merge seeds deferralCount in fallback path when preview blank`() {
        val outline = DirectorOutlineResult(chapterTitle = "派对初体验")
        val preview = DirectorPreviewResult(plotPreviewState = "")
        val review = DirectorReviewResult(selfCheckJson = null, playerPlan = "")

        val merged = service.mergeDirectorResults(outline, preview, review, null, """{"step":2,"duration":1,"deferralCount":1}""")

        val state = JSONObject(merged.plotPreviewState)
        assertTrue("fallback path must also carry deferralCount", state.has("deferralCount"))
        // B 空白无 chapterName 可判 → 归 0（避免误累加）
        assertEquals(0, state.getInt("deferralCount"))
    }

    @Test
    fun `merge does not flag when preview blank and no valid previous state`() {
        val outline = DirectorOutlineResult(chapterTitle = "派对初体验")
        val preview = DirectorPreviewResult(plotPreviewState = "")
        val review = DirectorReviewResult(selfCheckJson = null, playerPlan = "")

        val merged = service.mergeDirectorResults(outline, preview, review, null, null)

        val state = JSONObject(merged.plotPreviewState)
        assertEquals("B blank → deferralCount 0", 0, state.getInt("deferralCount"))
    }

    @Test
    fun `merge with no chapter name writes deferralCount zero`() {
        val outline = DirectorOutlineResult()
        val preview = DirectorPreviewResult(plotPreviewState = """{"step":2,"duration":1,"content":"x"}""")
        val review = DirectorReviewResult(selfCheckJson = null, playerPlan = "")

        val merged = service.mergeDirectorResults(outline, preview, review, null, null)

        val state = JSONObject(merged.plotPreviewState)
        assertEquals("no chapter name → deferralCount 0", 0, state.getInt("deferralCount"))
        assertFalse("A empty must not inject chapterTitle", state.has("chapterTitle"))
    }
}
