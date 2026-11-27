package com.ai.stargglechat.data.service

import com.ai.stargglechat.data.local.entity.adventure.ActorSchemeEntity
import com.ai.stargglechat.data.repository.RoomCardRepository
import com.ai.stargglechat.data.repository.RoomCardSceneRepository
import com.ai.stargglechat.data.repository.RoomDialogueEventRepository
import com.ai.stargglechat.data.repository.RoomDialogueHistoryRepository
import com.ai.stargglechat.data.repository.RoomDialogueHistorySummaryRepository
import com.ai.stargglechat.data.repository.RoomMemberRepository
import com.ai.stargglechat.data.repository.UserInfoRepository
import com.ai.stargglechat.network.service.RoomAdventureCallService
import com.ai.stargglechat.network.service.RoomAdventureCallService.ActorScheme
import io.mockk.mockk
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 验证角色/势力独立谋划的连续性门禁 [AdventureAgentService.mergeActorSchemes]：
 * - 并集保全：上一轮 ACTIVE 谋划缺 D 输出且未标终结 → 原样回退保全（世界不失忆）
 * - 新进入口：新 actor 须锚定既有素材（弱校验），无锚定拒绝进入
 * - 推进信任：已有谋划的 next_move/timeline 前移不做证据门禁（主角不在场时世界照转）
 * - 状态转移：D 标 RESOLVED/DROPPED → 尊重，不被并集保全复活
 * - 计数上限：ACTIVE ≤ maxActive，超出收束为 DROPPED
 * - 退化保护：已有谋划 D 输出字段过短 → 保留上一轮版本
 */
class MergeActorSchemesTest {

    private val service = AdventureAgentService(
        roomAdventureCallService = mockk<RoomAdventureCallService>(),
        roomAdventureService = mockk(),
        userInfoRepository = mockk<UserInfoRepository>(),
        roomCardRepository = mockk<RoomCardRepository>(),
        roomMemberRepository = mockk<RoomMemberRepository>(),
        roomDialogueHistoryRepository = mockk<RoomDialogueHistoryRepository>(),
        roomCardSceneRepository = mockk<RoomCardSceneRepository>(),
        roomDialogueHistorySummaryRepository = mockk<RoomDialogueHistorySummaryRepository>(),
        roomDialogueEventRepository = mockk<RoomDialogueEventRepository>()
    )

    private fun entity(actor: String, goal: String, nextMove: String, status: String = "ACTIVE") = ActorSchemeEntity(
        schemeId = "id_$actor",
        actorName = actor,
        roomId = "room1",
        goal = goal,
        currentStep = "推进中",
        nextMove = nextMove,
        status = status,
        updatedRoundId = 1L
    )

    private fun scheme(actor: String, goal: String, nextMove: String, status: String = "ACTIVE") = ActorScheme(
        actor = actor,
        goal = goal,
        nextMove = nextMove,
        status = status
    )

    private fun anchor(vararg texts: String) = texts.toList()

    // ==================== 并集保全 ====================

    @Test
    fun `preserves previous ACTIVE scheme when D forgets it`() {
        val previous = listOf(entity("青虹宗", "吞并北山矿脉垄断灵石来源", "向掌权者施压索要矿脉开采权"))

        // D 本轮只输出了另一势力（已锚定），遗漏青虹宗
        val merged = service.mergeActorSchemes(
            previous = previous,
            new = listOf(scheme("血月楼主", "追查遗物下落", "派影卫暗中监视")),
            anchorTexts = anchor("北山矿脉 血月楼主")
        )

        val names = merged.map { it.actor }
        assertTrue("forgotten ACTIVE scheme must be preserved", names.contains("青虹宗"))
        assertTrue("D new scheme admitted", names.contains("血月楼主"))
        val kept = merged.first { it.actor == "青虹宗" }
        assertEquals("previous goal preserved", "吞并北山矿脉垄断灵石来源", kept.goal)
        assertEquals("previous next_move preserved", "向掌权者施压索要矿脉开采权", kept.nextMove)
    }

    // ==================== 新进入口锚定 ====================

    @Test
    fun `rejects new actor with no anchor`() {
        val previous = emptyList<ActorSchemeEntity>()
        val merged = service.mergeActorSchemes(
            previous = previous,
            new = listOf(scheme("凭空影阁", "颠覆江湖秩序", "暗中渗透各派")),
            anchorTexts = anchor("北山矿脉 血月楼主 青虹宗")
        )

        assertTrue("unanchored new scheme must be rejected", merged.none { it.actor == "凭空影阁" })
    }

    @Test
    fun `admits new actor anchored in material`() {
        val previous = emptyList<ActorSchemeEntity>()
        val merged = service.mergeActorSchemes(
            previous = previous,
            new = listOf(scheme("青虹宗", "吞并北山矿脉垄断灵石来源", "向掌权者施压索要矿脉开采权")),
            anchorTexts = anchor("「青虹宗」宗主图谋北山矿脉")
        )

        assertTrue("anchored new scheme admitted", merged.any { it.actor == "青虹宗" })
    }

    @Test
    fun `admits new actor when anchor material absent`() {
        // 素材缺失（首轮无 NPC/地图）→ 无法验证不阻塞世界起步
        val merged = service.mergeActorSchemes(
            previous = emptyList(),
            new = listOf(scheme("青虹宗", "吞并北山矿脉垄断灵石来源", "向掌权者施压索要矿脉开采权")),
            anchorTexts = emptyList()
        )

        assertTrue("no-anchor-material → admit (graceful)", merged.any { it.actor == "青虹宗" })
    }

    // ==================== 推进信任（无证据门禁） ====================

    @Test
    fun `trusts advancement of existing scheme without evidence`() {
        val previous = listOf(entity("青虹宗", "吞并北山矿脉垄断灵石来源", "向掌权者施压索要矿脉开采权"))

        // 主角不在场，青虹宗自己推进到下一步——没有本轮"证据"，但仍须信任
        val merged = service.mergeActorSchemes(
            previous = previous,
            new = listOf(scheme("青虹宗", "吞并北山矿脉垄断灵石来源", "已夺矿脉，着手围剿管事余党")),
            anchorTexts = anchor("")
        )

        val advanced = merged.first { it.actor == "青虹宗" }
        assertEquals("next_move advanced without evidence gate", "已夺矿脉，着手围剿管事余党", advanced.nextMove)
    }

    // ==================== 状态转移 ====================

    @Test
    fun `honors D resolution and does not resurrect via union`() {
        val previous = listOf(entity("血月楼主", "追查遗物下落", "派影卫暗中监视"))

        val merged = service.mergeActorSchemes(
            previous = previous,
            new = listOf(scheme("血月楼主", "追查遗物下落", "遗物到手", status = "RESOLVED")),
            anchorTexts = anchor("")
        )

        val resolved = merged.first { it.actor == "血月楼主" }
        assertEquals("RESOLVED honored", "RESOLVED", resolved.status)
        assertEquals("only one row for resolved actor", 1, merged.count { it.actor == "血月楼主" })
    }

    // ==================== 计数上限 ====================

    @Test
    fun `caps active count and drops extras`() {
        val previous = emptyList<ActorSchemeEntity>()
        val new = (1..6).map { i ->
            scheme("势力$i", "目标$i 吞并北山矿脉垄断灵石来源", "下一步行动$i 向掌权者施压")
        }
        val merged = service.mergeActorSchemes(
            previous = previous,
            new = new,
            anchorTexts = anchor("势力1 势力2 势力3 势力4 势力5 势力6"),
            maxActive = 4
        )

        assertEquals("ACTIVE capped at 4", 4, merged.count { it.status == "ACTIVE" })
        assertEquals("extras dropped", 2, merged.count { it.status == "DROPPED" })
        assertEquals("first 4 kept active", listOf("势力1", "势力2", "势力3", "势力4"),
            merged.filter { it.status == "ACTIVE" }.map { it.actor })
    }

    @Test
    fun `cap prefers union-preserved actor over new entrant`() {
        // 上一轮满 4 个 ACTIVE；D 本轮遗忘势力4、引入新势力E（已锚定）
        // → 并集保全的势力4 不能被新进入者挤掉，新 E 收束为 DROPPED
        val previous = (1..4).map { i ->
            entity("势力$i", "目标$i 吞并北山矿脉垄断灵石来源", "下一步行动$i 向掌权者施压")
        }
        val new = (1..3).map { i ->
            scheme("势力$i", "目标$i 吞并北山矿脉垄断灵石来源", "已推进到下一步")
        } + scheme("新势力E", "目标E 吞并北山矿脉垄断灵石来源", "下一步行动E 向掌权者施压")

        val merged = service.mergeActorSchemes(
            previous = previous,
            new = new,
            anchorTexts = anchor("新势力E"),
            maxActive = 4
        )

        assertTrue("union-preserved actor kept ACTIVE", merged.any { it.actor == "势力4" && it.status == "ACTIVE" })
        assertTrue("new entrant dropped when over cap", merged.any { it.actor == "新势力E" && it.status == "DROPPED" })
    }

    // ==================== 退化保护 ====================

    @Test
    fun `keeps previous version when D output degenerates`() {
        val previous = listOf(entity("青虹宗", "吞并北山矿脉垄断灵石来源", "向掌权者施压索要矿脉开采权"))

        // D 输出字段过短（组合 < 12 字）→ 不可信，保留上一轮真实版本
        val merged = service.mergeActorSchemes(
            previous = previous,
            new = listOf(scheme("青虹宗", "等待", "观望")),
            anchorTexts = anchor("")
        )

        val kept = merged.first { it.actor == "青虹宗" }
        assertEquals("degenerate goal rejected → previous goal kept", "吞并北山矿脉垄断灵石来源", kept.goal)
        assertEquals("degenerate next_move rejected → previous next_move kept", "向掌权者施压索要矿脉开采权", kept.nextMove)
    }

    @Test
    fun `rejects new scheme with degenerate fields`() {
        val merged = service.mergeActorSchemes(
            previous = emptyList(),
            new = listOf(scheme("青虹宗", "等待", "观望")),
            anchorTexts = anchor("青虹宗")
        )
        assertFalse("degenerate new scheme rejected", merged.any { it.actor == "青虹宗" })
    }
}
