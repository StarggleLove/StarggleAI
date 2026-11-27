package com.ai.stargglechat.network.service

import com.ai.stargglechat.data.repository.UserInfoRepository
import io.mockk.mockk
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 验证「高潮锚兑现期限」链路（2026-09-07 死水循环归因——「明日议事厅」锚连续 3 轮推迟）：
 * 1. [RoomAdventureCallService.nextClimaxStreak]：A 高潮锚同名 → 累加，换锚/空白 → 归 0
 * 2. [RoomAdventureCallService.buildDirectorClimaxDeadlineGuard]：≥2 轮强制进入高潮事件本体；
 *    A 版（first_node 必须是事件本体）/ B 版（本章必须兑现）双文案；章节名换名规避在此封堵
 *
 * 背景：日志实测 A 的高潮锚「圣殿议事厅·三方角力摊牌」连续 3 轮未兑现（茶铺密谈→暗夜密信→
 * 夜探布衣，每轮 first_node 都是前夜/情报铺垫章）；原 [RoomAdventureCallService.nextDeferralCount]
 * 只认 B 章节名「前奏/前夕」字样，B 换章节名即绕过。本计数以 A 的锚定文本为判定源（代码计数）。
 */
class ClimaxDeadlineGuardTest {

    private val service = RoomAdventureCallService(mockk<UserInfoRepository>(), mockk(relaxed = true))

    // ==================== nextClimaxStreak ====================

    @Test
    fun `same title increments streak`() {
        assertEquals(
            1,
            service.nextClimaxStreak("圣殿议事厅·三方角力摊牌", """{"chapterTitle":"圣殿议事厅·三方角力摊牌"}""")
        )
        assertEquals(
            3,
            service.nextClimaxStreak("圣殿议事厅·三方角力摊牌", """{"chapterTitle":"圣殿议事厅·三方角力摊牌","climaxStreak":2}""")
        )
    }

    @Test
    fun `different title resets streak`() {
        // A 换锚（放弃旧锚开新弧）= 合法动作，计数归 0
        assertEquals(
            0,
            service.nextClimaxStreak("新弧线锚点", """{"chapterTitle":"圣殿议事厅·三方角力摊牌","climaxStreak":2}""")
        )
    }

    @Test
    fun `blank or missing title resets streak`() {
        assertEquals(0, service.nextClimaxStreak("", """{"chapterTitle":"旧锚","climaxStreak":5}"""))
        assertEquals(0, service.nextClimaxStreak("任意锚", null))
        assertEquals(0, service.nextClimaxStreak("任意锚", """{"climaxStreak":5}"""))
    }

    @Test
    fun `streak tolerates invalid previous state`() {
        assertEquals(0, service.nextClimaxStreak("锚", "not-json"))
    }

    // ==================== buildDirectorClimaxDeadlineGuard ====================

    @Test
    fun `guard empty below threshold`() {
        assertEquals("", service.buildDirectorClimaxDeadlineGuard(0, forDirectorA = true))
        assertEquals("", service.buildDirectorClimaxDeadlineGuard(1, forDirectorA = false))
    }

    @Test
    fun `guard fires for director A requiring first node as event body`() {
        val guard = service.buildDirectorClimaxDeadlineGuard(2, forDirectorA = true)
        assertTrue("must render A-side header", guard.contains("高潮锚兑现期限"))
        assertTrue("must state accumulated rounds", guard.contains("连续 2 轮未兑现"))
        assertTrue("first_node must be the event body", guard.contains("first_node 必须直接进入该高潮事件本体"))
        assertTrue("must forbid transition nodes", guard.contains("禁止再排「前夜/准备/收集情报/暗中布置」类过渡节点"))
        assertTrue("must allow explicit re-anchoring", guard.contains("重新定锚"))
    }

    @Test
    fun `guard fires for director B requiring chapter to land event`() {
        val guard = service.buildDirectorClimaxDeadlineGuard(3, forDirectorA = false)
        assertTrue("must render B-side header", guard.contains("高潮锚兑现期限"))
        assertTrue("chapter must land the event", guard.contains("本章**必须兑现高潮事件**"))
        assertTrue("tension must explode this chapter", guard.contains("张力必须在本章爆发兑现"))
        assertTrue("mid-climax continuation is legal", guard.contains("高潮持续期"))
    }
}
