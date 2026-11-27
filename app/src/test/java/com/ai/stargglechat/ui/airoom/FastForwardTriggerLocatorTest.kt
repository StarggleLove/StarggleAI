package com.ai.stargglechat.ui.airoom

import com.ai.stargglechat.data.model.MessageType
import com.ai.stargglechat.data.model.RoomMessage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * 固化 [AIRoomViewModel.findNearestUserMessageBefore] 定位口径（「重回」触发消息的 UI 兜底定位）：
 * - 在消息列表中向前找最近一条 USER 消息（不含目标自身）
 * - 目标不在列表 / 是首条 / 无前置用户消息 → null（调用方走 DB 真源或触发路径）
 *
 * 回归锚（2026-08-31 BUG）：撤回最新一轮（用户5+AI6）后点剩余最新 AI 消息（4）的重回，
 * 旧实现依赖会话级 lastUserMessageId/lastUserMessageContent（仍指向已撤回的消息5），
 * DB 清理被跳过后 sendMessage(消息5原文) 把已撤回消息复活上屏。
 * 修复后触发消息一律从 DB/消息列表真源定位，本函数为 UI 侧兜底。
 */
class FastForwardTriggerLocatorTest {

    private fun user(id: String, rhId: String) = RoomMessage(
        id = id,
        content = "用户消息$id",
        type = MessageType.USER,
        roomHistoryId = rhId
    )

    private fun ai(id: String, rhId: String) = RoomMessage(
        id = id,
        content = "AI回复$id",
        type = MessageType.AI,
        roomHistoryId = rhId,
        roleId = "999"
    )

    @Test
    fun `reverting latest ai message locates its preceding user message`() {
        val messages = listOf(
            user("1", "101"), ai("2", "102"),
            user("3", "103"), ai("4", "104"),
            user("5", "105"), ai("6", "106")
        )
        assertEquals("3", AIRoomViewModel.findNearestUserMessageBefore(messages, "4")?.id)
        assertEquals("5", AIRoomViewModel.findNearestUserMessageBefore(messages, "6")?.id)
    }

    @Test
    fun `after withdrawing latest round reverting remaining latest ai message locates correct trigger`() {
        // BUG 场景：1-6 撤回 5、6 后列表只剩 1-4，重回 4 应定位到 3（而非复活已撤回的 5）
        val messages = listOf(user("1", "101"), ai("2", "102"), user("3", "103"), ai("4", "104"))
        assertEquals("3", AIRoomViewModel.findNearestUserMessageBefore(messages, "4")?.id)
    }

    @Test
    fun `locates nearest user message not the earliest one`() {
        val messages = listOf(user("1", "101"), ai("2", "102"), user("3", "103"), ai("4", "104"))
        assertEquals("1", AIRoomViewModel.findNearestUserMessageBefore(messages, "2")?.id)
        assertEquals("3", AIRoomViewModel.findNearestUserMessageBefore(messages, "4")?.id)
    }

    @Test
    fun `returns null when no preceding user message exists`() {
        // 列表开头即 AI 消息（如开场白后点名触发）：前缀内无任何 USER 消息
        val messages = listOf(ai("0", "100"), ai("2", "102"), ai("4", "104"))
        assertNull(AIRoomViewModel.findNearestUserMessageBefore(messages, "4"))
    }

    @Test
    fun `returns nearest user message even when separated by intervening ai messages`() {
        // 固化口径：UI 兜底定位只看"前缀内最近的 USER"，中间隔 AI 消息不阻断
        // （该兜底仅在 AI 消息无 roomHistoryId 时启用；点名轮优先走 DB 真源路径）
        val messages = listOf(user("1", "101"), ai("2", "102"), ai("4", "104"))
        assertEquals("1", AIRoomViewModel.findNearestUserMessageBefore(messages, "4")?.id)
    }

    @Test
    fun `returns null when target message is not in list`() {
        val messages = listOf(user("1", "101"), ai("2", "102"))
        assertNull(AIRoomViewModel.findNearestUserMessageBefore(messages, "not-exist"))
    }

    @Test
    fun `returns null when target message is the first one`() {
        val messages = listOf(user("1", "101"), ai("2", "102"))
        assertNull(AIRoomViewModel.findNearestUserMessageBefore(messages, "1"))
    }

    @Test
    fun `returns null for empty message list`() {
        assertNull(AIRoomViewModel.findNearestUserMessageBefore(emptyList(), "1"))
    }
}
