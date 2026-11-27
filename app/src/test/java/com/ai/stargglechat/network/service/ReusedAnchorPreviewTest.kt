package com.ai.stargglechat.network.service

import com.ai.stargglechat.data.repository.UserInfoRepository
import com.ai.stargglechat.network.service.RoomAdventureCallService.DirectorOutlineResult
import com.ai.stargglechat.network.service.RoomAdventureCallService.DirectorPreviewResult
import com.ai.stargglechat.network.service.RoomAdventureCallService.DirectorReviewResult
import io.mockk.mockk
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 重回复用链路的纯函数测试（2026-09-11）：
 * 1. [RoomAdventureCallService.resolveReusedPlotPreviewState]：锚点整体覆盖 merge 产物
 * 2. [RoomAdventureCallService.buildReusedOutlineFromAnchor]：从被删记录各列合成导演A子集
 *
 * 核心约束（本文件用特征化测试钉住）：[RoomAdventureCallService.mergeDirectorResults] **非幂等**——
 * duration/deferralCount/climaxStreak 等计数器全部以 previousPlotPreviewState 为递推源。
 * 复用锚点已是 merge 后的完整状态，若当 B 基底再喂一次 merge，计数器会系统性漂移。
 */
class ReusedAnchorPreviewTest {

    private val service = RoomAdventureCallService(mockk<UserInfoRepository>(), mockk(relaxed = true))

    // ==================== resolveReusedPlotPreviewState ====================

    @Test
    fun `复用值整体覆盖merge产物`() {
        val outline = DirectorOutlineResult(chapterTitle = "琴儿派对初体验")
        val preview = DirectorPreviewResult(
            plotPreviewState = """{"step":2,"duration":1,"chapterName":"派对前奏","content":"指导正文"}"""
        )
        val merged = service.mergeDirectorResults(
            outline, preview, DirectorReviewResult(), null, """{"step":2,"duration":1,"deferralCount":1}"""
        )

        val anchor = """{"step":2,"duration":3,"chapterName":"门外之客","deferralCount":5}"""
        val result = RoomAdventureCallService.resolveReusedPlotPreviewState(merged, anchor)

        assertEquals("复用轮落库值 = 锚点原文（逐字复现首次执行）", anchor, result.plotPreviewState)
        assertEquals("非 plotPreviewState 字段不受覆盖影响", merged.chapterPreview, result.chapterPreview)
    }

    @Test
    fun `复用值为空时不覆盖`() {
        val merged = RoomAdventureCallService.SummaryBranchesResult(summary = "s", plotPreviewState = """{"step":2}""")

        assertEquals(
            "null → 回退 merge 产物",
            merged.plotPreviewState,
            RoomAdventureCallService.resolveReusedPlotPreviewState(merged, null).plotPreviewState
        )
        assertEquals(
            "空串 → 回退 merge 产物",
            merged.plotPreviewState,
            RoomAdventureCallService.resolveReusedPlotPreviewState(merged, "").plotPreviewState
        )
        assertEquals(
            "纯空白 → 回退 merge 产物",
            merged.plotPreviewState,
            RoomAdventureCallService.resolveReusedPlotPreviewState(merged, "   ").plotPreviewState
        )
    }

    @Test
    fun `二次merge会使deferralCount自增故复用禁止二次merge`() {
        val outline = DirectorOutlineResult(chapterTitle = "琴儿派对初体验")
        val preview = DirectorPreviewResult(
            plotPreviewState = """{"step":2,"duration":1,"chapterName":"派对前奏","content":"指导正文"}"""
        )
        val anchor = """{"step":2,"duration":1,"deferralCount":1,"chapterName":"派对前奏"}"""

        val first = service.mergeDirectorResults(outline, preview, DirectorReviewResult(), null, anchor)
        assertEquals(
            "锚点即「已 merge 过一次」的产出",
            2,
            JSONObject(first.plotPreviewState).getInt("deferralCount")
        )

        val second = service.mergeDirectorResults(outline, preview, DirectorReviewResult(), null, first.plotPreviewState)
        assertEquals(
            "把 merge 产物再当 previousPlotPreviewState 喂一次 → 计数器继续自增（merge 非幂等，" +
                    "所以复用轮必须整体覆盖而非二次 merge）",
            3,
            JSONObject(second.plotPreviewState).getInt("deferralCount")
        )
    }

    // ==================== buildReusedOutlineFromAnchor ====================

    @Test
    fun `从锚点记录合成导演A子集保留细纲与意图`() {
        val outline = RoomAdventureCallService.buildReusedOutlineFromAnchor(
            anchorPreviewState = """{"step":2,"chapterTitle":"坦白交易与欲望初启","arcTags":"误会重重、情感拉扯"}""",
            anchorChapterPreview = "主角与琴儿就单男展开坦诚对话",
            anchorNodeIntentsJson = """["琴儿主动提及菲蓉和丽丽","主角初步感受琴儿的矛盾"]"""
        )

        assertEquals("坦白交易与欲望初启", outline.chapterTitle)
        assertEquals("误会重重、情感拉扯", outline.arcTags)
        assertEquals("主角与琴儿就单男展开坦诚对话", outline.chapterPreview)
        assertEquals(
            listOf("琴儿主动提及菲蓉和丽丽", "主角初步感受琴儿的矛盾"),
            outline.nodeIntents
        )
    }

    @Test
    fun `锚点细纲列为空时对应字段留空`() {
        val outline = RoomAdventureCallService.buildReusedOutlineFromAnchor(
            anchorPreviewState = """{"chapterTitle":"门外之客"}""",
            anchorChapterPreview = null,
            anchorNodeIntentsJson = null
        )

        assertEquals("门外之客", outline.chapterTitle)
        assertEquals("细纲走空（chapter_preview 不写）", "", outline.chapterPreview)
        assertTrue("意图走空（chapter_preview_intents 写 \"[]\"）", outline.nodeIntents.isEmpty())
    }

    @Test
    fun `锚点JSON损坏或空白时不抛异常`() {
        val outline = RoomAdventureCallService.buildReusedOutlineFromAnchor(
            anchorPreviewState = "not-json",
            anchorChapterPreview = "细纲",
            anchorNodeIntentsJson = "not-json"
        )

        assertEquals("坏 JSON → chapterTitle 留空", "", outline.chapterTitle)
        assertEquals("细纲列非空仍可用（不因 JSON 坏而丢弃）", "细纲", outline.chapterPreview)
        assertTrue("坏 JSON 的意图列按空处理", outline.nodeIntents.isEmpty())

        val blank = RoomAdventureCallService.buildReusedOutlineFromAnchor(null, null, null)
        assertEquals("", blank.chapterTitle)
        assertEquals("", blank.chapterPreview)
        assertTrue(blank.nodeIntents.isEmpty())
    }
}
