package com.ai.stargglechat.network.service

import com.ai.stargglechat.data.repository.UserInfoRepository
import com.ai.stargglechat.data.util.AgentPromptBuilder
import io.mockk.mockk
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 验证「实力进展门禁」链路（题材核心纠偏——纵向成长主线防真空）：
 * 1. [RoomAdventureCallService.computeNoProgressStreak]：本轮有实力/资源获取 → 归 0，无 → +1（封顶 99）
 * 2. [RoomAdventureCallService.applyNoProgressStreak]：写入 plotPreviewState；空白状态跳过；上一轮空白 → 归 0（首轮不计数）
 * 3. [RoomAdventureCallService.buildDirectorPowerProgressGuard]：连续 ≥3 轮无获取才注入；仅超凡（现代题材不注入）；
 *    A 版（弧线硬节点）/ B 版（本章必须落地）双文案
 * 4. 主 LLM 实力获取锚：AgentPromptBuilder.buildPlotPreviewSection 在 streak≥3 且超凡时渲染
 *
 * 背景：2026-09-06 实测超凡世界连续 7 章境界 0 提升（测灵根→前往→入住→熟悉→演武→拜师→对峙，
 * 全程嘴炮）——纵向成长是题材核心主线却无任何跨轮实力获取计数器。判定源 = 6.5d 状态对账
 * （实力描述前后比对 + 主角资产获得），不信 B 自报（自报口径污染先例：假危机 step3 自证）。
 */
class PowerProgressStreakTest {

    private val service = RoomAdventureCallService(mockk<UserInfoRepository>(), mockk(relaxed = true))

    // ==================== computeNoProgressStreak ====================

    @Test
    fun `no gain increments streak`() {
        assertEquals(1, service.computeNoProgressStreak(0, powerChanged = false, playerAssetsGained = false))
        assertEquals(4, service.computeNoProgressStreak(3, powerChanged = false, playerAssetsGained = false))
    }

    @Test
    fun `power description change resets streak`() {
        assertEquals(0, service.computeNoProgressStreak(3, powerChanged = true, playerAssetsGained = false))
    }

    @Test
    fun `player asset gain resets streak`() {
        assertEquals(0, service.computeNoProgressStreak(5, powerChanged = false, playerAssetsGained = true))
    }

    @Test
    fun `streak capped at 99`() {
        assertEquals(99, service.computeNoProgressStreak(99, powerChanged = false, playerAssetsGained = false))
    }

    // ==================== applyNoProgressStreak ====================

    @Test
    fun `apply writes streak into state json`() {
        val state = """{"step":2,"satisfyingType":""}"""
        val applied = service.applyNoProgressStreak(state, """{"noProgressStreak":2}""", powerChanged = false, playerAssetsGained = false)
        assertTrue(applied.contains(""""noProgressStreak":3"""))
    }

    @Test
    fun `apply resets to zero when previous state blank first round`() {
        val state = """{"step":2,"satisfyingType":""}"""
        val applied = service.applyNoProgressStreak(state, null, powerChanged = false, playerAssetsGained = false)
        assertTrue("首轮不计数", applied.contains(""""noProgressStreak":0"""))
    }

    @Test
    fun `apply skips blank preview state`() {
        assertEquals("", service.applyNoProgressStreak("", """{"noProgressStreak":5}""", powerChanged = false, playerAssetsGained = false))
    }

    @Test
    fun `apply tolerates invalid previous state`() {
        val state = """{"step":2}"""
        val applied = service.applyNoProgressStreak(state, "not-json", powerChanged = false, playerAssetsGained = false)
        assertTrue(applied.contains(""""noProgressStreak":1"""))
    }

    // ==================== isPowerAsset（归零信号白名单，2026-09-07 信号源收窄） ====================

    @Test
    fun `info props are not power assets`() {
        // 2026-09-07 日志归因反例：这三类道具每轮进账把 noProgressStreak 持续归零
        assertFalse(service.isPowerAsset(RoomAdventureCallService.ExtractedAsset("青衫长老的玉符", "item", "received", "用于紧急传讯")))
        assertFalse(service.isPowerAsset(RoomAdventureCallService.ExtractedAsset("密信纸条", "item", "青衫长老截获后转交", "布衣势力内部传讯密信")))
        assertFalse(service.isPowerAsset(RoomAdventureCallService.ExtractedAsset("保守派人员名单", "item", "青衫长老转交", "明日议事厅出场人员")))
    }

    @Test
    fun `power assets hit whitelist by name`() {
        listOf(
            RoomAdventureCallService.ExtractedAsset("青木诀", "item", "obtained", "黄级功法"),
            RoomAdventureCallService.ExtractedAsset("回春丹药", "item", "purchased", "疗伤"),
            RoomAdventureCallService.ExtractedAsset("玄铁剑", "equip", "purchased", "凡兵"),
            RoomAdventureCallService.ExtractedAsset("聚灵阵图", "item", "obtained", "聚灵阵布设图"),
            RoomAdventureCallService.ExtractedAsset("青木长生诀传承", "item", "bestowed", "玄级功法"),
            RoomAdventureCallService.ExtractedAsset("下品灵石", "item", "paid", "货币")
        ).forEach { asset ->
            assertTrue("实力向资产应命中白名单: ${asset.name}", service.isPowerAsset(asset))
        }
    }

    @Test
    fun `core asset bypasses whitelist`() {
        assertTrue(
            service.isPowerAsset(RoomAdventureCallService.ExtractedAsset("神秘玉牌", "item", "received", "来历不明", isCore = true))
        )
    }

    @Test
    fun `desc keywords alone do not qualify`() {
        // desc 含实力词但 name/type 不含 → 不算（只匹配 name/type，防描述句误伤）
        assertFalse(
            service.isPowerAsset(RoomAdventureCallService.ExtractedAsset("玉符", "item", "received", "灵力灌入可发信号"))
        )
    }

    // ==================== buildDirectorPowerProgressGuard ====================

    @Test
    fun `guard empty below threshold`() {
        assertEquals("", service.buildDirectorPowerProgressGuard(0, isModern = false))
        assertEquals("", service.buildDirectorPowerProgressGuard(2, isModern = false))
    }

    @Test
    fun `guard empty for modern genre`() {
        assertEquals("", service.buildDirectorPowerProgressGuard(9, isModern = true))
        assertEquals("", service.buildDirectorPowerProgressGuard(9, isModern = true, forDirectorA = true))
    }

    @Test
    fun `guard fires at threshold for director B`() {
        val guard = service.buildDirectorPowerProgressGuard(3, isModern = false)
        assertTrue("must render 门禁 header", guard.contains("实力进展门禁"))
        assertTrue("must reference accumulated rounds", guard.contains("已连续 3 轮"))
        assertTrue("must force realized acquisition", guard.contains("当场到手或当场习得"))
        assertTrue("must allow path clarification fallback", guard.contains("获取路径明确化"))
        assertTrue("must write chapter_harvest", guard.contains("chapter_harvest"))
        assertTrue("must forbid transit chapter consumption", guard.contains("禁止本章再以纯位移/安顿/观光/言语交锋消耗"))
    }

    @Test
    fun `guard fires for director A with arc-level text`() {
        val guard = service.buildDirectorPowerProgressGuard(4, isModern = false, forDirectorA = true)
        assertTrue("must render A-side header", guard.contains("实力进展硬节点"))
        assertTrue("must schedule acquisition as nearest node", guard.contains("排为最近节点"))
        assertTrue("must forbid transit-only chapters", guard.contains("禁止再规划纯位移/安顿/观光型章节"))
    }

    // ==================== 主 LLM 实力获取锚 ====================

    @Test
    fun `main llm renders power anchor at threshold for fantasy`() {
        // 实力获取锚渲染在结果锚点报告分支内（hasReportFields），须带任一锚点字段
        val preview = """{"step":2,"chapterName":"西行碰撞","satisfyingType":"","noProgressStreak":3}"""
        val section = AgentPromptBuilder.buildPlotPreviewSection(preview, isModern = false)
        assertTrue("must render 实力获取锚", section.contains("实力获取锚"))
        assertTrue("must demand realized gain", section.contains("禁止只写「即将获得」"))
    }

    @Test
    fun `main llm omits power anchor below threshold or modern`() {
        val below = """{"step":2,"chapterName":"西行碰撞","satisfyingType":"","noProgressStreak":2}"""
        assertFalse(AgentPromptBuilder.buildPlotPreviewSection(below, isModern = false).contains("实力获取锚"))

        val modern = """{"step":2,"chapterName":"西行碰撞","satisfyingType":"","noProgressStreak":9}"""
        assertFalse("现代题材无境界线，不注入", AgentPromptBuilder.buildPlotPreviewSection(modern, isModern = true).contains("实力获取锚"))
    }
}
