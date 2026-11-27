package com.ai.stargglechat.network.service

import com.ai.stargglechat.data.repository.UserInfoRepository
import com.ai.stargglechat.data.service.PlayerStateCache
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 首轮前置提取（Phase 3.5，2026-09-08）单元测试。
 *
 * 背景：首轮导演 A/B 不再盲跑——主 LLM 回复前先由 [RoomAdventureCallService.extractOpeningFoundation]
 * 基于「世界设定+力量体系+开场白+用户消息」提取主角实力坐标/财富/金手指种子+开场白NPC，
 * 落库并更新 playerCache 后再跑 A/B（A 拿到实力锚与选角边界，B 经 A 的 scene_roster 间接拿到）。
 *
 * 覆盖：
 * - 开场白空白短路（不触发 LLM 调用）
 * - 前置提取的输入 prompt 锚点：力量体系节注入（实力坐标锚定的承重墙，见 2026-09-06 首轮实力坐标锚）
 * - 主角快照序列化 round-trip（Phase 3.5b 写开场白记录 → 第 2 轮 Phase 2 恢复链的数据面）
 */
class OpeningFoundationTest {

    private val service = RoomAdventureCallService(mockk<UserInfoRepository>(), mockk(relaxed = true))

    // ==================== extractOpeningFoundation：短路 ====================

    @Test
    fun `开场白空白短路返回空结果`() = runTest {
        val result = service.extractOpeningFoundation(
            sceneDescription = "修仙世界",
            openingLine = "",
            userMessage = "我睁开眼",
            userMainSettings = null,
            roomPowerDesc = null,
            userId = "u1"
        )

        assertTrue("无开场白时主线应为空", result.mainStorylines.isEmpty())
        assertTrue("无开场白时资产应为空", result.assets.isEmpty())
        assertTrue("无开场白时NPC应为空", result.npcs.isEmpty())
        assertEquals("无开场白时实力应为空", null, result.powerDescription)
        assertEquals("无开场白时财富应为空", null, result.wealthDescription)
        assertEquals("无开场白时金手指应为空", null, result.goldenFinger)
    }

    // ==================== buildWorldFoundationUserPrompt：前置提取输入锚点 ====================

    @Test
    fun `力量体系非空时注入独立节`() {
        val prompt = RoomAdventureCallService.buildWorldFoundationUserPrompt(
            sceneDescription = "青云宗世界",
            openingLine = "叶凡睁开眼，手中握着一枚神秘玉佩。",
            userMessage = "我看看玉佩",
            aiReply = "玉佩微光流转……",
            roomPowerDesc = "练气/筑基/金丹……",
            userMainSettings = null
        )

        assertTrue("力量体系节必须注入（前置提取实力坐标按体系术语锚定的输入）", prompt.contains("## 力量体系"))
        assertTrue(prompt.contains("练气/筑基/金丹"))
    }

    @Test
    fun `力量体系为空时不注入体系节`() {
        val prompt = RoomAdventureCallService.buildWorldFoundationUserPrompt(
            sceneDescription = "都市世界",
            openingLine = "林晨走进写字楼。",
            userMessage = "我上楼",
            aiReply = "电梯门开了……",
            roomPowerDesc = "",
            userMainSettings = null
        )

        assertFalse("空体系不得注入空节", prompt.contains("## 力量体系"))
    }

    @Test
    fun `开场白与首轮发言节存在`() {
        val prompt = RoomAdventureCallService.buildWorldFoundationUserPrompt(
            sceneDescription = "修仙世界",
            openingLine = "开场白内容",
            userMessage = "用户发言",
            aiReply = "AI回复",
            roomPowerDesc = null,
            userMainSettings = "主角设定"
        )

        assertTrue(prompt.contains("## 开场白"))
        assertTrue(prompt.contains("开场白内容"))
        assertTrue(prompt.contains("## 首轮用户发言"))
        assertTrue(prompt.contains("用户发言"))
        assertTrue("用户核心设定必须随注入（金手指三源扫描的第一优先级来源）", prompt.contains("## 用户核心设定"))
        assertTrue(prompt.contains("主角设定"))
    }

    // ==================== 主角快照 round-trip：前置写入 → 第 2 轮恢复 ====================

    @Test
    fun `前置实力与财富写入后快照往返还原`() {
        val cache = PlayerStateCache()
        cache.updatePowerDescription("练气二层，灵根初显，可勉强御使一阶符箓")
        cache.updateWealthDescription("50金币 30银币")

        val snapshot = cache.toSnapshot()
        assertTrue("快照必须携带实力描述（A/B 与第 2 轮恢复的数据面）", snapshot.contains("练气二层"))
        assertTrue(snapshot.contains("50金币"))

        val restored = PlayerStateCache()
        restored.loadFromSnapshot(snapshot)
        assertEquals("实力描述往返一致", "练气二层，灵根初显，可勉强御使一阶符箓", restored.powerDescription)
        assertEquals("财富描述往返一致", "50金币 30银币", restored.wealthDescription)
    }

    @Test
    fun `前置未取得实力时快照不虚构坐标`() {
        // 前置失败路径：实力留空 → 快照输出「未知」占位而非编造境界
        // （默认兜底「初入此界，尚未展现任何实力」由 6.5c-fallback 统一负责，此处不预设）
        val cache = PlayerStateCache()
        val snapshot = cache.toSnapshot()

        val restored = PlayerStateCache()
        restored.loadFromSnapshot(snapshot)
        assertTrue("空实力经「未知」占位往返后应保持空（不得虚构）", restored.powerDescription.isNullOrBlank())
    }
}
