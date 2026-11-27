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
 * 验证助力缺口门禁（2026-09-07 危机/助力四向平衡）：
 * 1. [RoomAdventureCallService.nextAssistGap]：B 报告 plotAssist 非空 → 归 0；空白/缺失 → 上轮+1
 *    （封顶99）；B 报告空白 → 保持原值（失败轮不改变缺口事实，同 nextEscalateStreak 口径）
 * 2. [RoomAdventureCallService.buildDirectorAssistGuard]：连续≥2轮无助力且上轮非高潮（step4）→
 *    B 输入硬门禁「本章必须安排实质助力」（形态=危机中的转机，助力是杠杆不取消冲突）；
 *    <2 或高潮轮 → 空串（高潮连发合法不泄压，gap 照计数出高潮即触发）
 * 3. mergeDirectorResults 主分支/空白兜底分支均持久化 assistGap
 *
 * 背景：实测开局三连危机（抓矿炮灰→断臂杀监察逃跑→残臂被追杀+新麻烦）全程零助力。
 * 根因=plot_assist 字段与形态清单齐全但无跨轮缺口对账，且既有门禁全在危机侧加压
 * （结算门禁/避战升级令/死水烈度锁死），B 被张力门槛推向危机、助力永远轮空。
 * 设计：门槛=2（危机连发2轮是张力合法，第3轮必须给助力——用户裁决「识别到上章一直处于危机，
 * 本章就给助力」）；危机中的转机形态使助力不与危机弧线互斥。
 */
class AssistGapGuardTest {

    private val service = RoomAdventureCallService(mockk<UserInfoRepository>(), mockk(relaxed = true))

    // ==================== nextAssistGap ====================

    @Test
    fun `resets gap when plot assist present`() {
        val preview = previewWith(assist = "追兵内讧互相猜忌，主角趁乱脱身", prevStep = 3)
        assertEquals(0, service.nextAssistGap(preview, """{"step":3,"assistGap":2}"""))
    }

    @Test
    fun `increments gap when plot assist blank`() {
        val preview = previewWith(assist = "", prevStep = 3)
        assertEquals(3, service.nextAssistGap(preview, """{"step":3,"assistGap":2}"""))
    }

    @Test
    fun `increments gap when plot assist field missing`() {
        val preview = DirectorPreviewResult(plotPreviewState = """{"step":2}""")
        assertEquals(1, service.nextAssistGap(preview, """{"step":2,"assistGap":0}"""))
    }

    @Test
    fun `first round without previous starts from zero`() {
        val preview = previewWith(assist = "", prevStep = 1)
        assertEquals(1, service.nextAssistGap(preview, null))
    }

    @Test
    fun `keeps gap when preview blank`() {
        // B 失败轮不提供信息，缺口事实存续（同 escalateStreak 口径）
        assertEquals(
            2,
            service.nextAssistGap(DirectorPreviewResult(plotPreviewState = ""), """{"step":2,"assistGap":2}""")
        )
    }

    @Test
    fun `tolerates invalid previous state`() {
        val preview = previewWith(assist = "", prevStep = 2)
        assertEquals(1, service.nextAssistGap(preview, "not-json"))
    }

    @Test
    fun `caps gap at 99`() {
        val preview = previewWith(assist = "", prevStep = 2)
        assertEquals(99, service.nextAssistGap(preview, """{"step":2,"assistGap":99}"""))
    }

    // ==================== buildDirectorAssistGuard ====================

    @Test
    fun `guard empty below threshold`() {
        assertEquals("", service.buildDirectorAssistGuard(0, prevStep = 2))
        assertEquals("", service.buildDirectorAssistGuard(1, prevStep = 2))
    }

    @Test
    fun `guard renders at threshold with streak count`() {
        val guard = service.buildDirectorAssistGuard(2, prevStep = 3)
        assertTrue("must render header", guard.contains("助力缺口"))
        assertTrue("must carry streak count", guard.contains("2"))
        assertTrue("must demand substantive assist", guard.contains("实质助力"))
        assertTrue("must allow crisis-embedded relief", guard.contains("转机"))
        assertTrue("must keep protagonist as acting subject", guard.contains("杠杆"))
        assertTrue("must not cancel conflict", guard.contains("取消冲突"))
        // 2026-09-07 主角自力型助力：天赋/资源/陷阱反杀也算助力（连续危机后绝地翻盘的合法形态，
        // 不写进 plotAssist 会被误判缺口继续强注外力，打断自力爽点结构）
        assertTrue("must include self-powered assist form", guard.contains("自力"))
        assertTrue("must include worked example", guard.contains("样例"))
        // 2026-09-07 五级优先阶梯：助力按凭空感排序（自力>既有关系>主角智谋>道具技能>世界随机恩赐），
        // 防 flash 偷懒挑最省事的被动内讧（重复用显假）；随机恩赐垫底+禁连续两轮同款；
        // 安全区泄压阀（逃入禁地边缘/宗门势力范围）是危机合法出路
        assertTrue("must rank by priority", guard.contains("优先阶梯"))
        assertTrue("must allow safe-zone escape valve", guard.contains("安全区") && guard.contains("禁地"))
        assertTrue("must forbid repeated random windfall", guard.contains("连续两轮"))
        assertTrue("must demote random windfall", guard.contains("垫底"))
    }

    @Test
    fun `json template carries plot assist worked example`() {
        // plot_assist 字段定义/JSON 模板示例值须含完整实例（人物×处境×动作×借力点）——
        // 实测 B(flash) 对类目词组执行差、对具体样例模仿好，零实例=类目空转（2026-09-07 实测三连危机零助力）
        val template = service.buildDirectorPreviewJsonTemplate()
        assertTrue("template must mention self-powered form", template.contains("自力"))
        assertTrue("template must carry worked example value", template.contains("追兵"))
    }

    @Test
    fun `guard exempt during climax`() {
        // 高潮连发合法不泄压；gap 照计数，出高潮即触发
        assertEquals("", service.buildDirectorAssistGuard(3, prevStep = 4))
        assertTrue(service.buildDirectorAssistGuard(3, prevStep = 3).contains("助力缺口"))
    }

    // ==================== mergeDirectorResults 持久化 assistGap ====================

    @Test
    fun `merge resets assist gap in main path when assist present`() {
        val outline = DirectorOutlineResult(chapterTitle = "绝地逢生")
        val preview = previewWith(assist = "老矿工暗中指路", prevStep = 3)
        val review = DirectorReviewResult(selfCheckJson = null, playerPlan = "")

        val merged = service.mergeDirectorResults(outline, preview, review, null, """{"step":3,"duration":1,"assistGap":2}""")

        assertEquals(0, JSONObject(merged.plotPreviewState).optInt("assistGap"))
    }

    @Test
    fun `merge increments assist gap in main path when assist blank`() {
        val outline = DirectorOutlineResult(chapterTitle = "追杀加剧")
        val preview = previewWith(assist = "", prevStep = 3)
        val review = DirectorReviewResult(selfCheckJson = null, playerPlan = "")

        val merged = service.mergeDirectorResults(outline, preview, review, null, """{"step":3,"duration":1,"assistGap":1}""")

        assertEquals(2, JSONObject(merged.plotPreviewState).optInt("assistGap"))
    }

    @Test
    fun `merge keeps assist gap in fallback path when preview blank`() {
        val outline = DirectorOutlineResult(chapterTitle = "妖族夜袭")
        val preview = DirectorPreviewResult(plotPreviewState = "")
        val review = DirectorReviewResult(selfCheckJson = null, playerPlan = "")

        val merged = service.mergeDirectorResults(
            outline, preview, review, null, """{"step":2,"duration":1,"assistGap":2}"""
        )

        assertEquals("fallback path must keep assistGap", 2, JSONObject(merged.plotPreviewState).optInt("assistGap"))
    }

    private fun previewWith(assist: String, prevStep: Int): DirectorPreviewResult {
        val state = JSONObject().apply {
            put("step", prevStep)
            if (assist.isNotBlank()) put("plotAssist", assist)
        }
        return DirectorPreviewResult(plotPreviewState = state.toString())
    }
}
