package com.ai.stargglechat.data.service

import com.ai.stargglechat.data.local.entity.adventure.RoomMapRoleInfoEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 固化 buildSceneNpcSummary 的 NPC 展示集选择口径（selectSceneSummaryNpcs 纯函数）：
 * - 有交互记忆（room_map_role_memory 非空）：按活跃 Top-N roleId 过滤，保持 DB 查询原序（现行为不变）
 * - 无交互记忆：默认返回空（现行为；未登场预设 NPC 不混入「当前场景NPC」节）
 * - 无交互记忆 + includeWithoutMemory=true：按 roleName 字母序回退取 Top-N
 *   （首轮/重回首轮兜底——开场白 NPC 已注册但交互记忆必空，交互门控曾把
 *   「当前场景NPC设定列表」整节清空，主LLM/导演A/B 首轮拿不到任何场景NPC）
 *
 * 背景：2026-09-12 实测首轮主LLM请求无场景NPC列表（主角不认识开场白NPC），
 * 根因 = 交互记忆门控 + Phase 2.8 早于 3.5b 注册的时序双重叠加。
 */
class SceneNpcSummarySelectionTest {

    private fun npc(roleId: String, roleName: String) = RoomMapRoleInfoEntity(
        roleId = roleId,
        roomId = "room1",
        sceneId = "scene1",
        roleName = roleName
    )

    @Test
    fun `with interaction memory filters by active role ids preserving order`() {
        val sceneNpcs = listOf(npc("r1", "林母"), npc("r2", "王铁匠"), npc("r3", "李掌柜"))
        val active = setOf("r3", "r1")

        val selected = RoomAdventureService.selectSceneSummaryNpcs(
            sceneNpcs = sceneNpcs,
            topActiveRoleIds = active,
            topN = 5,
            includeWithoutMemory = false
        )

        assertEquals(listOf("林母", "李掌柜"), selected.map { it.roleName })
    }

    @Test
    fun `without interaction memory returns empty by default`() {
        val sceneNpcs = listOf(npc("r1", "林母"), npc("r2", "王铁匠"))

        val selected = RoomAdventureService.selectSceneSummaryNpcs(
            sceneNpcs = sceneNpcs,
            topActiveRoleIds = emptySet(),
            topN = 5,
            includeWithoutMemory = false
        )

        assertTrue(selected.isEmpty())
    }

    @Test
    fun `without interaction memory falls back to name ordered top n when allowed`() {
        val sceneNpcs = listOf(npc("r1", "王铁匠"), npc("r2", "林母"), npc("r3", "李掌柜"))

        val selected = RoomAdventureService.selectSceneSummaryNpcs(
            sceneNpcs = sceneNpcs,
            topActiveRoleIds = emptySet(),
            topN = 5,
            includeWithoutMemory = true
        )

        assertEquals(listOf("李掌柜", "林母", "王铁匠"), selected.map { it.roleName })
    }

    @Test
    fun `fallback without memory caps at top n`() {
        val sceneNpcs = listOf(
            npc("r1", "陈五"), npc("r2", "林母"), npc("r3", "王铁匠"),
            npc("r4", "李掌柜"), npc("r5", "赵六"), npc("r6", "钱七")
        )

        val selected = RoomAdventureService.selectSceneSummaryNpcs(
            sceneNpcs = sceneNpcs,
            topActiveRoleIds = emptySet(),
            topN = 5,
            includeWithoutMemory = true
        )

        assertEquals(5, selected.size)
        assertEquals(listOf("李掌柜", "林母", "王铁匠", "赵六", "钱七"), selected.map { it.roleName })
    }

    @Test
    fun `with memory but no matching ids stays empty`() {
        val sceneNpcs = listOf(npc("r1", "林母"))

        val selected = RoomAdventureService.selectSceneSummaryNpcs(
            sceneNpcs = sceneNpcs,
            topActiveRoleIds = setOf("ghost"),
            topN = 5,
            includeWithoutMemory = true
        )

        assertTrue(selected.isEmpty())
    }

    @Test
    fun `fallback with empty candidates returns empty`() {
        val selected = RoomAdventureService.selectSceneSummaryNpcs(
            sceneNpcs = emptyList(),
            topActiveRoleIds = emptySet(),
            topN = 5,
            includeWithoutMemory = true
        )

        assertTrue(selected.isEmpty())
    }
}
