// data/repository/MemoryChangeLogRepository.kt
package com.ai.stargglechat.data.repository

import com.ai.stargglechat.data.local.dao.MemoryChangeLogDao
import com.ai.stargglechat.data.local.entity.MemoryChangeLogEntity
import com.ai.stargglechat.data.local.entity.UserDialogueEventEntity
import com.ai.stargglechat.data.util.SnowflakeIdGenerator

/**
 * 记忆变更日志仓库（append-only）。
 * 只写入 ADD/MOD/DEL 记录与按截止时间回溯，不做更新与删除；
 * 事务边界由调用方（RoomDatabase.withTransaction）负责。
 */
class MemoryChangeLogRepository(private val dao: MemoryChangeLogDao) {
    private val snowflakeIdGenerator = SnowflakeIdGenerator(datacenterId = 0, workerId = 0)

    /** 记录一次 user_perception 变更（oldValue 为空表示首次 ADD，否则 MOD） */
    suspend fun appendPerceptionChange(
        roleId: String,
        userId: String,
        sceneId: String?,
        targetId: String,
        op: String,
        oldValue: String?,
        newValue: String?,
        sourceHistoryId: String?,
        batchId: String?
    ): MemoryChangeLogEntity {
        val log = MemoryChangeLogEntity(
            logId = snowflakeIdGenerator.nextIdString(),
            roleId = roleId,
            userId = userId,
            sceneId = sceneId,
            tableName = MemoryChangeLogEntity.TABLE_PERCEPTION,
            targetId = targetId,
            op = op,
            oldValue = oldValue,
            newValue = newValue,
            sourceHistoryId = sourceHistoryId,
            batchId = batchId
        )
        dao.insert(log)
        return log
    }

    /**
     * 批量记录事件变更：ADD 时 oldValue=null、newValue=事件文本；
     * DEL 时 oldValue=事件文本、newValue=null。
     */
    suspend fun appendEventChanges(
        events: List<UserDialogueEventEntity>,
        op: String,
        batchId: String? = null,
        sourceHistoryId: String? = null
    ) {
        if (events.isEmpty()) return
        val logs = events.map { event ->
            MemoryChangeLogEntity(
                logId = snowflakeIdGenerator.nextIdString(),
                roleId = event.roleId,
                userId = event.userId,
                sceneId = event.sceneId,
                tableName = MemoryChangeLogEntity.TABLE_EVENT,
                targetId = event.eventId,
                op = op,
                oldValue = if (op == MemoryChangeLogEntity.OP_DEL) event.eventText else null,
                newValue = if (op == MemoryChangeLogEntity.OP_DEL) null else event.eventText,
                sourceHistoryId = sourceHistoryId ?: event.sourceHistoryId,
                batchId = batchId
            )
        }
        dao.insertAll(logs)
    }

    /** 通用变更日志写入（role_live_state 等非专用表用） */
    suspend fun appendChange(
        tableName: String,
        roleId: String,
        userId: String,
        sceneId: String?,
        targetId: String,
        op: String,
        oldValue: String?,
        newValue: String?,
        sourceHistoryId: String?,
        batchId: String?
    ): MemoryChangeLogEntity {
        val log = MemoryChangeLogEntity(
            logId = snowflakeIdGenerator.nextIdString(),
            roleId = roleId,
            userId = userId,
            sceneId = sceneId,
            tableName = tableName,
            targetId = targetId,
            op = op,
            oldValue = oldValue,
            newValue = newValue,
            sourceHistoryId = sourceHistoryId,
            batchId = batchId
        )
        dao.insert(log)
        return log
    }

    /** 取截止时间前最近一条可回滚的 perception 状态日志（排除 DEL） */
    suspend fun getLatestPerceptionStateBefore(
        roleId: String,
        userId: String,
        sceneId: String,
        cutoff: Long
    ): MemoryChangeLogEntity? =
        dao.getLatestPerceptionStateBefore(roleId, userId, sceneId, cutoff)

    /** 取截止时间前最近一条可回滚的指定表状态日志（排除 DEL） */
    suspend fun getLatestStateBefore(
        tableName: String,
        roleId: String,
        userId: String,
        sceneId: String,
        cutoff: Long
    ): MemoryChangeLogEntity? =
        dao.getLatestStateBefore(tableName, roleId, userId, sceneId, cutoff)

    suspend fun getBySourceHistoryId(historyId: String): List<MemoryChangeLogEntity> =
        dao.getBySourceHistoryId(historyId)

    /** 生成雪花 ID */
    fun nextId(): String = snowflakeIdGenerator.nextIdString()
}
