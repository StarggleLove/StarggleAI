package com.ai.stargglechat.network.service

import com.ai.stargglechat.data.repository.UserInfoRepository
import com.ai.stargglechat.network.service.RoomAdventureCallService.DirectorOutlineResult
import com.ai.stargglechat.network.service.RoomAdventureCallService.DirectorPreviewResult
import com.ai.stargglechat.network.service.RoomAdventureCallService.DirectorReviewResult
import io.mockk.mockk
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 验证主角 stakes 因果链（2026-09-07 遗留赌注追踪）：
 * 1. [RoomAdventureCallService.nextPendingStakes]：全量替换制——B 本轮主角条目 stakes 非空即用新值
 *    （延续则自然含遗留语义、了结则换新，全信任导演重估）；B 输出缺失/无主角条目/stakes 空白 →
 *    保留上轮（链不断，与 nextEscalateStreak「失败轮保持」口径一致）
 * 2. [RoomAdventureCallService.buildPendingStakesSection]：遗留非空注入「上章遗留赌注」节
 *    （安置三选一：织入本章冲突/判定已了结/暂缓，禁默默蒸发），空则不注入
 * 3. mergeDirectorResults 主分支/空白兜底分支均持久化 pendingStakes
 *
 * 背景：实测——主角告密（张三偷银）后 B 报告主角 stakes=「可能被张三围堵」，下章该赌注凭空蒸发
 * （张三再未寻仇，因果链断裂）。病根=character_motivation 每章重开新局，stakes 无跨轮载体；
 * 修复=stakes 全量透传下轮 B 输入+表态制安置，不加轮数硬门禁（B 自主设计，避免定时损失）。
 */
class PendingStakesChainTest {

    private val service = RoomAdventureCallService(mockk<UserInfoRepository>(), mockk(relaxed = true))

    // ==================== nextPendingStakes ====================

    @Test
    fun `extracts protagonist stakes from current preview`() {
        val preview = previewWithProtagonistStakes("可能被张三围堵寻仇")
        assertEquals("可能被张三围堵寻仇", service.nextPendingStakes(preview, null))
    }

    @Test
    fun `replaces stale stakes with newest protagonist stakes`() {
        val preview = previewWithProtagonistStakes("被债主上门逼债")
        assertEquals(
            "被债主上门逼债",
            service.nextPendingStakes(preview, """{"step":2,"pendingStakes":"可能被张三围堵寻仇"}""")
        )
    }

    @Test
    fun `keeps previous stakes when protagonist stakes blank`() {
        // B 输出了主角条目但 stakes 空白 → 保留上轮遗留（链不断）
        val preview = previewWithProtagonistStakes("")
        assertEquals(
            "可能被张三围堵寻仇",
            service.nextPendingStakes(preview, """{"step":2,"pendingStakes":"可能被张三围堵寻仇"}""")
        )
    }

    @Test
    fun `keeps previous stakes and excludes npc stakes when protagonist entry missing`() {
        // B 只输出了配角（主角条目缺失）→ 配角 stakes 不入链，保留上轮遗留
        val preview = DirectorPreviewResult(
            plotPreviewState = """{"step":2,"characterMotivation":[{"name":"张三","role":"反派","stakes":"被村长逐出村子"}]}"""
        )
        assertEquals(
            "可能被张三围堵寻仇",
            service.nextPendingStakes(preview, """{"step":2,"pendingStakes":"可能被张三围堵寻仇"}""")
        )
    }

    @Test
    fun `no stakes anywhere yields empty`() {
        val preview = previewWithProtagonistStakes("")
        assertEquals("", service.nextPendingStakes(preview, null))
    }

    @Test
    fun `keeps previous stakes when preview blank`() {
        // B 失败轮不丢链
        assertEquals(
            "可能被张三围堵寻仇",
            service.nextPendingStakes(
                DirectorPreviewResult(plotPreviewState = ""),
                """{"pendingStakes":"可能被张三围堵寻仇"}"""
            )
        )
    }

    @Test
    fun `tolerates invalid previous state`() {
        val preview = previewWithProtagonistStakes("被债主上门逼债")
        assertEquals("被债主上门逼债", service.nextPendingStakes(preview, "not-json"))
    }

    @Test
    fun `tolerates invalid current state keeps previous`() {
        assertEquals(
            "可能被张三围堵寻仇",
            service.nextPendingStakes(
                DirectorPreviewResult(plotPreviewState = "not-json"),
                """{"pendingStakes":"可能被张三围堵寻仇"}"""
            )
        )
    }

    private fun previewWithProtagonistStakes(stakes: String): DirectorPreviewResult {
        val motivation = JSONArray().apply {
            put(JSONObject().apply {
                put("name", "陈让")
                put("role", "主角")
                if (stakes.isNotBlank()) put("stakes", stakes)
            })
        }
        val state = JSONObject().apply {
            put("step", 2)
            put("characterMotivation", motivation)
        }
        return DirectorPreviewResult(plotPreviewState = state.toString())
    }

    // ==================== buildPendingStakesSection ====================

    @Test
    fun `section empty when no pending stakes`() {
        assertEquals("", service.buildPendingStakesSection(""))
        assertEquals("", service.buildPendingStakesSection(null))
    }

    @Test
    fun `section renders settlement triad and carries stakes`() {
        val section = service.buildPendingStakesSection("可能被张三围堵寻仇")

        assertTrue("must render header", section.contains("上章遗留赌注"))
        assertTrue("must carry stakes text", section.contains("可能被张三围堵寻仇"))
        assertTrue("must offer continue option", section.contains("织入本章冲突"))
        assertTrue("must offer settle option", section.contains("判定已了结"))
        assertTrue("must offer defer option", section.contains("暂缓"))
        assertTrue("must forbid silent evaporation", section.contains("禁止默默蒸发"))
        assertTrue("must anchor causality", section.contains("因果"))
    }

    // ==================== mergeDirectorResults 持久化 pendingStakes ====================

    @Test
    fun `merge persists protagonist stakes in main path`() {
        val outline = DirectorOutlineResult(chapterTitle = "妖族夜袭")
        val preview = DirectorPreviewResult(
            plotPreviewState = """{"step":3,"duration":1,"characterMotivation":[{"name":"陈让","role":"主角","stakes":"张三怀恨在心伺机报复"}]}"""
        )
        val review = DirectorReviewResult(selfCheckJson = null, playerPlan = "")

        val merged = service.mergeDirectorResults(outline, preview, review, null, """{"step":2,"duration":1}""")

        val state = JSONObject(merged.plotPreviewState)
        assertEquals("张三怀恨在心伺机报复", state.optString("pendingStakes"))
    }

    @Test
    fun `merge keeps previous stakes in fallback path when preview blank`() {
        val outline = DirectorOutlineResult(chapterTitle = "妖族夜袭")
        val preview = DirectorPreviewResult(plotPreviewState = "")
        val review = DirectorReviewResult(selfCheckJson = null, playerPlan = "")

        val merged = service.mergeDirectorResults(
            outline, preview, review, null, """{"step":2,"duration":1,"pendingStakes":"可能被张三围堵寻仇"}"""
        )

        val state = JSONObject(merged.plotPreviewState)
        assertEquals("fallback path must carry pendingStakes", "可能被张三围堵寻仇", state.optString("pendingStakes"))
    }
}
