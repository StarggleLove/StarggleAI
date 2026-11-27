// data/repository/RoomDialogueEventRepository.kt
package com.ai.stargglechat.data.repository

import com.ai.stargglechat.data.util.SnowflakeIdGenerator
import com.ai.stargglechat.data.local.dao.RoomDialogueEventDao
import com.ai.stargglechat.data.local.entity.RoomDialogueEventEntity

class RoomDialogueEventRepository(private val dao: RoomDialogueEventDao) {
    private val snowflakeIdGenerator = SnowflakeIdGenerator(datacenterId = 0, workerId = 0)

    companion object {
        /** 事件时间线最大保留条数 */
        const val MAX_EVENTS = 20
    }

    /**
     * 获取用于总结提示中的事件时间线字符串。
     * 格式：每条一行，编号 + 事件文本。
     */
    suspend fun getEventsForSummary(
        roomId: String,
        userId: String,
        maxEvents: Int = MAX_EVENTS
    ): String {
        val events = dao.getByRoomAndUser(roomId, userId, maxEvents)
        if (events.isEmpty()) return ""
        return events.joinToString("\n") { it.eventText }
    }

    /**
     * 追加事件并自动 FIFO 淘汰。
     * 插入新事件后，如果总数超过 MAX_EVENTS，删除最旧的超出条数。
     */
    suspend fun appendEvents(
        events: List<RoomDialogueEventEntity>,
        roomId: String,
        userId: String
    ) {
        if (events.isEmpty()) return
        dao.insertAll(events)
        val totalCount = dao.countByRoomAndUser(roomId, userId)
        val excess = totalCount - MAX_EVENTS
        if (excess > 0) {
            dao.deleteOldest(roomId, userId, excess)
        }
    }

    /** 删除指定房间和用户的所有事件 */
    suspend fun deleteByRoomAndUser(roomId: String, userId: String): Boolean =
        dao.deleteByRoomAndUser(roomId, userId) > 0

    /** 生成雪花 ID */
    fun nextId(): String = snowflakeIdGenerator.nextIdString()
}
