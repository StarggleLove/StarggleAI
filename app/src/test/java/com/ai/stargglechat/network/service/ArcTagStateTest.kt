package com.ai.stargglechat.network.service

import com.ai.stargglechat.data.repository.UserInfoRepository
import io.mockk.mockk
import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 验证弧线剧情标签轮转（2026-09-08 剧情核心/爽点主张）：
 * [RoomAdventureCallService.nextArcTagState] 的四条口径——
 * 1. 新签空白（A 失败/未输出）→ 原样保留（链不断，同 pendingStakes 口径）
 * 2. 与当前相同（弧线推进期沿用）→ 不变
 * 3. 换签 → 旧 current 展平入 history 头部、按 ARC_TAG_HISTORY_MAX=4 截断（近2弧）
 * 4. legacy/非法 JSON → 按空白历史处理（fail-open）
 */
class ArcTagStateTest {

    private val service = RoomAdventureCallService(mockk<UserInfoRepository>(), mockk(relaxed = true))

    @Test
    fun `keeps current and history when new tags blank`() {
        val prev = """{"arcTags":"扮猪吃虎、人前显圣","arcTagHistory":["明珠蒙尘","慧眼识珠"]}"""
        val (current, history) = service.nextArcTagState("", prev)
        assertEquals("扮猪吃虎、人前显圣", current)
        assertEquals(listOf("明珠蒙尘", "慧眼识珠"), historyList(history))
    }

    @Test
    fun `keeps state when tags unchanged`() {
        val prev = """{"arcTags":"扮猪吃虎、人前显圣","arcTagHistory":["旧3","旧4"]}"""
        val (current, history) = service.nextArcTagState("扮猪吃虎、人前显圣", prev)
        assertEquals("扮猪吃虎、人前显圣", current)
        assertEquals(listOf("旧3", "旧4"), historyList(history))
    }

    @Test
    fun `archives old tags into history head on change`() {
        val prev = """{"arcTags":"扮猪吃虎、人前显圣","arcTagHistory":["旧3","旧4"]}"""
        val (current, history) = service.nextArcTagState("幕后黑手、全员内鬼", prev)
        assertEquals("幕后黑手、全员内鬼", current)
        assertEquals(listOf("扮猪吃虎", "人前显圣", "旧3", "旧4"), historyList(history))
    }

    @Test
    fun `history truncates to cap of four`() {
        val prev = """{"arcTags":"甲、乙","arcTagHistory":["丙","丁","戊"]}"""
        val (current, history) = service.nextArcTagState("新1、新2", prev)
        assertEquals("新1、新2", current)
        // 近2弧=4个单标签上限，「戊」被截断
        assertEquals(listOf("甲", "乙", "丙", "丁"), historyList(history))
    }

    @Test
    fun `history deduplicates retired tags`() {
        val prev = """{"arcTags":"甲、乙","arcTagHistory":["甲"]}"""
        val (_, history) = service.nextArcTagState("新1、新2", prev)
        assertEquals(listOf("甲", "乙"), historyList(history))
    }

    @Test
    fun `first round without previous starts clean`() {
        val (current, history) = service.nextArcTagState("绝处逢生、极限反杀", null)
        assertEquals("绝处逢生、极限反杀", current)
        assertEquals(0, historyList(history).size)
    }

    @Test
    fun `blank new tags with no previous returns empty pair`() {
        val (current, history) = service.nextArcTagState("", null)
        assertEquals("", current)
        assertEquals(0, historyList(history).size)
    }

    @Test
    fun `tolerates invalid previous state`() {
        val (current, history) = service.nextArcTagState("祸水东引、坐收渔利", "not-json")
        assertEquals("祸水东引、坐收渔利", current)
        assertEquals(0, historyList(history).size)
    }

    @Test
    fun `history json round trips as tag array`() {
        val (_, history) = service.nextArcTagState("新1、新2", """{"arcTags":"甲、乙","arcTagHistory":["丙"]}""")
        val arr = JSONArray(history)
        assertEquals("甲", arr.optString(0))
        assertEquals("乙", arr.optString(1))
        assertEquals("丙", arr.optString(2))
    }

    private fun historyList(historyJson: String): List<String> = buildList {
        val arr = JSONArray(historyJson)
        for (i in 0 until arr.length()) add(arr.optString(i))
    }
}
