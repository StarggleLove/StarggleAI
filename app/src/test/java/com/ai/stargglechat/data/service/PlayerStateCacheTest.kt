package com.ai.stargglechat.data.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 固化 PlayerStateCache 社会资本三字段（势力背景/声望/人脉）的序列化/反序列化口径：
 * - toSnapshot 输出三行（势力背景:/声望:/人脉:），位于称号之后
 * - loadFromSnapshot 正确解析回三字段
 * - update 方法全量覆盖；空白字段不输出；load 重置为 null
 *
 * 背景：社会资本是用户快照的「真侧」素材（区别于各NPC主观认知 impression），
 * 导演信息差对账（见 InfoAsymmetrySchemeTest）依赖它做「深藏不露/暗牌反杀」设计。
 */
class PlayerStateCacheTest {

    @Test
    fun `snapshot round trip preserves social capital fields`() {
        val cache = PlayerStateCache()
        cache.updateFactionDescription("昊天宗外门弟子,掌门暗中赏识")
        cache.updateReputationDescription("京都年轻一代第一剑修")
        cache.updateConnectionsDescription("天机阁阁主欠我一个情,血月楼楼主旧识")

        val snapshot = cache.toSnapshot()
        assertEquals("昊天宗外门弟子,掌门暗中赏识", cache.factionDescription)
        assertEquals("京都年轻一代第一剑修", cache.reputationDescription)
        assertEquals("天机阁阁主欠我一个情,血月楼楼主旧识", cache.connectionsDescription)

        val reloaded = PlayerStateCache()
        reloaded.loadFromSnapshot(snapshot)
        assertEquals("昊天宗外门弟子,掌门暗中赏识", reloaded.factionDescription)
        assertEquals("京都年轻一代第一剑修", reloaded.reputationDescription)
        assertEquals("天机阁阁主欠我一个情,血月楼楼主旧识", reloaded.connectionsDescription)
    }

    @Test
    fun `snapshot omits social capital lines when blank`() {
        val cache = PlayerStateCache()
        cache.updatePowerDescription("筑基期三层")

        val snapshot = cache.toSnapshot()
        assertFalse("must not emit 势力背景 when blank", snapshot.contains("势力背景:"))
        assertFalse("must not emit 声望 when blank", snapshot.contains("声望:"))
        assertFalse("must not emit 人脉 when blank", snapshot.contains("人脉:"))
    }

    @Test
    fun `loadFromSnapshot resets social capital to null when absent`() {
        val cache = PlayerStateCache()
        cache.updateFactionDescription("旧势力")
        cache.loadFromSnapshot("位置: 京都 | 生命: 健康\n实力描述: 练气三层")

        assertNull("must reset faction on reload without the field", cache.factionDescription)
    }

    // ==================== 金手指资产行（isCore=true，"金手指:" 行） ====================

    @Test
    fun `golden finger asset line round trips with desc`() {
        val cache = PlayerStateCache()
        cache.addAsset("噬雷残剑", "special", 1, "引动雷电伤敌", isCore = true)

        val snapshot = cache.toSnapshot()
        assertTrue("金手指行输出", snapshot.contains("金手指: 噬雷残剑(引动雷电伤敌)"))

        val reloaded = PlayerStateCache()
        reloaded.loadFromSnapshot(snapshot)
        val asset = reloaded.findAsset("噬雷残剑")
        assertEquals("round-trip 后类型归 special", "special", asset?.type)
        assertEquals("round-trip 后 desc 保留", "引动雷电伤敌", asset?.desc)
    }

    @Test
    fun `golden finger asset renders unlock progress format`() {
        // 解锁进度渲染格式（applyGoldenFingerUnlockIfRecycled 写入口径）
        val cache = PlayerStateCache()
        cache.addAsset("噬雷残剑", "special", 1, "已揭露1/3层；功能:驭雷", isCore = true)

        val snapshot = cache.toSnapshot()
        assertTrue("进度格式透传", snapshot.contains("金手指: 噬雷残剑(已揭露1/3层；功能:驭雷)"))

        val reloaded = PlayerStateCache()
        reloaded.loadFromSnapshot(snapshot)
        // desc 含全角分号/括号内的逗号：解析须保住整段 desc 不被截断
        assertEquals("已揭露1/3层；功能:驭雷", reloaded.findAsset("噬雷残剑")?.desc)
    }

    @Test
    fun `legacy plain golden finger line without desc still parses`() {
        // 旧格式兼容：金手指: 噬雷残剑（无括号 desc）
        val cache = PlayerStateCache()
        cache.loadFromSnapshot("位置: 京都 | 生命: 健康\n金手指: 噬雷残剑,旧玉佩")

        val sword = cache.findAsset("噬雷残剑")
        val jade = cache.findAsset("旧玉佩")
        assertEquals("噬雷残剑", sword?.name)
        assertNull("无 desc 的旧格式", sword?.desc)
        assertEquals("旧玉佩", jade?.name)
        assertEquals("解析侧默认 isCore=true（金手指行整体为核心资产）", sword?.isCore, jade?.isCore)
        assertTrue(sword?.isCore == true)
    }

    // ==================== updateAssetDesc（解锁进度刷新入口） ====================

    @Test
    fun `updateAssetDesc overwrites even when desc already present`() {
        val cache = PlayerStateCache()
        cache.addAsset("噬雷残剑", "special", 1, "引动雷电伤敌", isCore = true)

        val updated = cache.updateAssetDesc("噬雷残剑", "已揭露2/3层；功能:驭雷/雷体")

        assertTrue("命中并更新", updated)
        // addAsset 同名只补空 desc；updateAssetDesc 必须**强制覆盖**（旧 desc 非空也刷新）
        assertEquals("已揭露2/3层；功能:驭雷/雷体", cache.findAsset("噬雷残剑")?.desc)
    }

    @Test
    fun `updateAssetDesc blank desc clears and missing asset returns false`() {
        val cache = PlayerStateCache()
        cache.addAsset("噬雷残剑", "special", 1, "旧描述", isCore = true)

        assertTrue("空 desc 清空", cache.updateAssetDesc("噬雷残剑", ""))
        assertNull(cache.findAsset("噬雷残剑")?.desc)

        assertFalse("资产不存在返回 false", cache.updateAssetDesc("不存在", "x"))
    }
}
