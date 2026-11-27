package com.ai.stargglechat.network.agent

import com.ai.stargglechat.data.repository.UserInfoRepository
import com.ai.stargglechat.network.llm.LlmConfigResolver
import com.ai.stargglechat.network.service.RoomAdventureCallService
import io.mockk.mockk
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * B-lite 契约的两条硬约束：
 * 1. 状态字段必须复用 6.5d 的根级 key，否则结算落库静默失效；
 * 2. 输出解析失败必须返回空结果（fail-open），不能阻断主叙事。
 */
class TurnDirectorLiteTest {

    private val service = RoomAdventureCallService(
        mockk<UserInfoRepository>(relaxed = true),
        mockk<LlmConfigResolver>(relaxed = true)
    )

    private fun envelope(content: String): JSONObject = JSONObject().apply {
        put(
            "choices",
            JSONArray().put(
                JSONObject().put(
                    "message",
                    JSONObject().put("content", content)
                )
            )
        )
    }

    @Test
    fun `parses recap state scene and npc moves from root level contract`() {
        val content = JSONObject().apply {
            put("recap", "上一轮拿到了铜钥匙")
            put(
                "assets_gained",
                JSONArray().put(
                    JSONObject().apply {
                        put("name", "铜钥匙")
                        put("type", "item")
                        put("acquire_type", "拾取")
                        put("desc", "锈迹斑斑")
                    }
                )
            )
            put(
                "location_changes",
                JSONArray().put(JSONObject().put("map_name", "旧宅"))
            )
            put(
                "npc_moves",
                JSONArray().put(
                    JSONObject().apply {
                        put("actor", "管家")
                        put("move", "封锁大门")
                        put("consequence", "主角暂时无法离开")
                    }
                )
            )
            put(
                "npc_updates",
                JSONArray().put(
                    JSONObject().apply {
                        put("name", "琴儿")
                        put("action", "UPDATE")
                        put("identity", "未婚妻")
                        put("memo", "刚做好晚饭")
                    }
                )
            )
            put(
                "scene",
                JSONObject().apply {
                    put("location", "旧宅大厅")
                    put("situation", "门外传来脚步声")
                    put("pressure", "有人追来")
                    put("opportunity", "侧门未锁")
                    put("hooks", JSONArray().put("检查壁炉").put("从侧门离开"))
                }
            )
        }

        val result = service.parseTurnDirectorLiteResponse(envelope(content.toString()))

        assertEquals("上一轮拿到了铜钥匙", result.recap)
        assertEquals(1, result.worldChanges.assetsGained.size)
        assertEquals("铜钥匙", result.worldChanges.assetsGained[0].name)
        assertEquals(1, result.worldChanges.locationChanges.size)
        assertEquals("旧宅", result.worldChanges.locationChanges[0].mapName)
        assertEquals("管家", result.npcMoves[0].actor)
        assertEquals(1, result.npcUpdates.size)
        assertEquals("琴儿", result.npcUpdates[0].name)
        assertEquals("UPDATE", result.npcUpdates[0].action)
        assertEquals("未婚妻", result.npcUpdates[0].identity)
        assertEquals("刚做好晚饭", result.npcUpdates[0].memo)
        assertEquals("旧宅大厅", result.scene.location)
        assertEquals(2, result.scene.hooks.size)
        assertTrue(result.scene.hooks.contains("从侧门离开"))
    }

    @Test
    fun `empty content degrades to empty result`() {
        val result = service.parseTurnDirectorLiteResponse(envelope(""))
        assertTrue(result.recap.isBlank())
        assertTrue(result.worldChanges.isEmpty)
        assertTrue(result.scene.location.isBlank())
        assertTrue(result.npcMoves.isEmpty())
    }

    @Test
    fun `malformed json degrades to empty result`() {
        val result = service.parseTurnDirectorLiteResponse(envelope("not a json"))
        assertTrue(result.recap.isBlank())
        assertTrue(result.worldChanges.isEmpty)
        assertTrue(result.npcMoves.isEmpty())
    }

    @Test
    fun `prompt keeps free-adventure contract and world-change keys`() {
        val system = TurnDirectorLitePrompt.system()
        assertTrue(system.contains("自由冒险"))
        assertTrue(system.contains("不设计章节名"))
        assertTrue(system.contains("用户本轮发言是最高优先级"))
        assertTrue(system.contains("NPC 建档口径"))
        assertTrue(system.contains("初始值"))

        val user = TurnDirectorLitePrompt.user(
            TurnDirectorLiteInput(
                userMessage = "我推开侧门",
                previousAiReply = "管家封锁了大门",
                sceneDescription = "旧宅",
                userMainSettings = null,
                playerSnapshot = null,
                sceneNpcSummary = null,
                taskLinesSummary = null
            )
        )
        assertTrue(user.contains("我推开侧门"))
        assertTrue(user.contains("管家封锁了大门"))
        assertTrue(user.contains("assets_gained"))
        assertTrue(user.contains("scene"))
        assertTrue(user.contains("npc_moves"))
        assertTrue(user.contains("npc_updates"))
    }
}
