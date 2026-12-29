// data/repository/UserDialogueEventRepository.kt
package com.ai.stargglechat.data.repository

import com.ai.stargglechat.data.util.SnowflakeIdGenerator
import com.ai.stargglechat.data.local.dao.UserDialogueEventDao
import com.ai.stargglechat.data.local.entity.UserDialogueEventEntity

/**
 * 单人 1v1 聊天事件时间线仓库（Tier 1），语义对齐 [RoomDialogueEventRepository]：
 * 只追加，FIFO 裁剪责任在 Repository（追加后按总数删最旧），调用方无需关心上限。
 */
class UserDialogueEventRepository(private val dao: UserDialogueEventDao) {
    private val snowflakeIdGenerator = SnowflakeIdGenerator(datacenterId = 0, workerId = 0)

    companion object {
        /** 事件时间线最大保留条数 */
        const val MAX_EVENTS = 20
    }

    /**
     * 获取用于总结提示中的事件时间线字符串。
     * 格式：每条一行；无事件返回空串（prompt 侧据此省略整段）。
     */
    suspend fun getEventsForSummary(
        roleId: String,
        userId: String,
        maxEvents: Int = MAX_EVENTS
    ): String {
        val events = dao.getByRoleAndUser(roleId, userId, maxEvents)
        if (events.isEmpty()) return ""
        return events.joinToString("\n") { it.eventText }
    }

    /**
     * 追加事件并自动 FIFO 淘汰。
     * 插入新事件后，如果总数超过 MAX_EVENTS，删除最旧的超出条数。
     */
    suspend fun appendEvents(
        events: List<UserDialogueEventEntity>,
        roleId: String,
        userId: String
    ) {
        if (events.isEmpty()) return
        dao.insertAll(events)
        val totalCount = dao.countByRoleAndUser(roleId, userId)
        val excess = totalCount - MAX_EVENTS
        if (excess > 0) {
            dao.deleteOldest(roleId, userId, excess)
        }
    }

    /** 删除指定角色和用户的所有事件（清空记忆） */
    suspend fun deleteByRoleAndUser(roleId: String, userId: String): Boolean =
        dao.deleteByRoleAndUser(roleId, userId) > 0

    /** 删除指定场景的事件（删除会话场景时级联清理） */
    suspend fun deleteByRoleUserScene(roleId: String, userId: String, sceneId: String): Boolean =
        dao.deleteByRoleUserScene(roleId, userId, sceneId) > 0

    /** 按溯源对话记录物理删除事件（存量清理/测试用；撤回改走软失效） */
    suspend fun deleteBySourceHistoryId(historyId: String): Boolean =
        dao.deleteBySourceHistoryId(historyId) > 0

    /** 取来源对话的全部事件（含 SUPERSEDED 墓碑，撤回软失效前读取） */
    suspend fun getBySourceHistoryId(historyId: String): List<UserDialogueEventEntity> =
        dao.getBySourceHistoryId(historyId)

    /** 撤回软失效：来源事件由 ACTIVE 置 SUPERSEDED（保留墓碑） */
    suspend fun supersedeBySourceHistoryId(historyId: String): Boolean =
        dao.supersedeBySourceHistoryId(historyId) > 0

    /** 变体切换同步事件归属：仅新活跃变体（或存量无归属）的事件保持/恢复 ACTIVE */
    suspend fun syncActiveVariant(historyId: String, newIndex: Int): Boolean =
        dao.syncActiveVariant(historyId, newIndex) > 0

    /** 生成雪花 ID */
    fun nextId(): String = snowflakeIdGenerator.nextIdString()
}
