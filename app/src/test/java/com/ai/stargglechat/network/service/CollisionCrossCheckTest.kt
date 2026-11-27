package com.ai.stargglechat.network.service

import com.ai.stargglechat.data.repository.UserInfoRepository
import io.mockk.mockk
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 验证 collision_status 交叉复核链路（判定源物理事实化——防 B 自报 landed 短路避战升级令）：
 * 1. [RoomAdventureCallService.hasCollisionCostSignal]：受伤/损失/财富变化/负面社会资本任一即有代价信号
 * 2. [RoomAdventureCallService.applyCollisionCrossCheck]：B 报 landed 但无代价信号 → 降级 avoided 并
 *    escalateStreak=prev+1（封顶3）；有代价信号/avoided/na/空白 → 原样（只降不升）
 *
 * 背景：2026-09-07 日志实测——B（flash）把「刺客被金叶逼退/传话即走」（有惊无险）虚报 landed →
 * nextEscalateStreak 每轮归 0、避战升级令永不触发；与假危机 step3 自证同病（判定源被 B 自报污染）。
 * 复核信号源 = 6.5d 状态对账（物理事实），不信 B 自报。
 */
class CollisionCrossCheckTest {

    private val service = RoomAdventureCallService(mockk<UserInfoRepository>(), mockk(relaxed = true))

    private val landedState = """{"step":2,"collisionStatus":"landed"}"""
    private val avoidedPrev = """{"escalateStreak":1}"""

    private fun changes(
        health: Boolean = false,
        removed: Boolean = false,
        wealth: Boolean = false,
        negativeSocial: Boolean = false,
        positiveSocial: Boolean = false
    ): RoomAdventureCallService.WorldStateChanges {
        return RoomAdventureCallService.WorldStateChanges(
            healthChanges = if (health) listOf(RoomAdventureCallService.HealthStateChange("陈让", "轻伤")) else emptyList(),
            assetsRemoved = if (removed) listOf(RoomAdventureCallService.RemovedAsset("玉符")) else emptyList(),
            wealthDescriptionUpdates = if (wealth) listOf(RoomAdventureCallService.WealthDescriptionUpdate("灵石耗尽")) else emptyList(),
            socialCapitalUpdates = buildList {
                if (negativeSocial) add(RoomAdventureCallService.SocialCapitalUpdate("connections", "与横疤统领结怨"))
                if (positiveSocial) add(RoomAdventureCallService.SocialCapitalUpdate("connections", "与青衫长老建立初步联系"))
            }
        )
    }

    // ==================== hasCollisionCostSignal ====================

    @Test
    fun `no cost signal when all empty`() {
        assertEquals(false, service.hasCollisionCostSignal(changes()))
    }

    @Test
    fun `any physical cost counts as signal`() {
        assertTrue(service.hasCollisionCostSignal(changes(health = true)))
        assertTrue(service.hasCollisionCostSignal(changes(removed = true)))
        assertTrue(service.hasCollisionCostSignal(changes(wealth = true)))
        assertTrue(service.hasCollisionCostSignal(changes(negativeSocial = true)))
    }

    @Test
    fun `positive social alone is not a cost signal`() {
        // 「结识新盟友」类增益社会资本不算碰撞代价（防增益记录豁免复核）
        assertEquals(false, service.hasCollisionCostSignal(changes(positiveSocial = true)))
    }

    // ==================== applyCollisionCrossCheck ====================

    @Test
    fun `landed without cost downgrades to avoided and bumps streak`() {
        val applied = service.applyCollisionCrossCheck(landedState, avoidedPrev, changes())
        assertTrue(applied.contains(""""collisionStatus":"avoided""""))
        assertTrue(applied.contains(""""escalateStreak":2"""))
    }

    @Test
    fun `landed with health change stays landed`() {
        val applied = service.applyCollisionCrossCheck(landedState, avoidedPrev, changes(health = true))
        assertTrue(applied.contains(""""collisionStatus":"landed""""))
    }

    @Test
    fun `landed with negative social stays landed`() {
        // 「当众对抗无伤」类合法 landed 依赖负面社会资本兜底
        val applied = service.applyCollisionCrossCheck(landedState, avoidedPrev, changes(negativeSocial = true))
        assertTrue(applied.contains(""""collisionStatus":"landed""""))
    }

    @Test
    fun `landed with only positive social downgrades`() {
        val applied = service.applyCollisionCrossCheck(landedState, avoidedPrev, changes(positiveSocial = true))
        assertTrue(applied.contains(""""collisionStatus":"avoided""""))
    }

    @Test
    fun `avoided is not upgraded back`() {
        // 只降不升：B 报 avoided 时代码不凭空改写
        val state = """{"step":2,"collisionStatus":"avoided"}"""
        val applied = service.applyCollisionCrossCheck(state, """{"escalateStreak":0}""", changes(health = true))
        assertTrue(applied.contains(""""collisionStatus":"avoided""""))
    }

    @Test
    fun `missing status is untouched`() {
        val state = """{"step":2}"""
        val applied = service.applyCollisionCrossCheck(state, avoidedPrev, changes())
        assertEquals(state, applied)
    }

    @Test
    fun `blank state returns as is`() {
        assertEquals("", service.applyCollisionCrossCheck("", avoidedPrev, changes()))
    }

    @Test
    fun `streak capped at 3`() {
        val applied = service.applyCollisionCrossCheck(landedState, """{"escalateStreak":3}""", changes())
        assertTrue(applied.contains(""""escalateStreak":3"""))
    }

    @Test
    fun `first tracked round starts streak at 1`() {
        val applied = service.applyCollisionCrossCheck(landedState, null, changes())
        assertTrue(applied.contains(""""escalateStreak":1"""))
    }
}
