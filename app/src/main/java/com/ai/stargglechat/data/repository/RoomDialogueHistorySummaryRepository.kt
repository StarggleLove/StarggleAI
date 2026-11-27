// data/repository/RoomDialogueHistorySummaryRepository.kt
package com.ai.stargglechat.data.repository

import com.ai.stargglechat.data.util.SnowflakeIdGenerator
import com.ai.stargglechat.data.local.dao.RoomDialogueHistorySummaryDao
import com.ai.stargglechat.data.local.entity.RoomDialogueHistorySummaryEntity

class RoomDialogueHistorySummaryRepository(private val dao: RoomDialogueHistorySummaryDao) {
    private val snowflakeIdGenerator = SnowflakeIdGenerator(datacenterId = 0, workerId = 0)

    suspend fun getRecentSummaries(
        roomId: String,
        userId: String,
        isRefined: String? = null,
        sceneId: String? = null,
        limit: Int = 5
    ) = dao.getRecentSummaries(roomId, userId, isRefined, sceneId, limit)

    suspend fun createSummary(entity: RoomDialogueHistorySummaryEntity): RoomDialogueHistorySummaryEntity {
        val final = if (entity.dialogueSummaryId.isBlank()) {
            entity.copy(dialogueSummaryId = snowflakeIdGenerator.nextIdString())
        } else entity
        dao.insert(final)
        return final
    }

    suspend fun batchCreate(entities: List<RoomDialogueHistorySummaryEntity>): List<RoomDialogueHistorySummaryEntity> {
        val list = entities.map { e ->
            if (e.dialogueSummaryId.isBlank()) e.copy(dialogueSummaryId = snowflakeIdGenerator.nextIdString()) else e
        }
        dao.insertAll(list)
        return list
    }

    suspend fun deleteByRoomAndUser(roomId: String, userId: String): Boolean =
        dao.deleteByRoomAndUser(roomId, userId) > 0

    /** 通过 room_history_id 关联，精准删除指定 scene 的总结（不影响同 room 其他场景） */
    suspend fun deleteBySceneId(sceneId: String): Boolean =
        dao.deleteBySceneId(sceneId) > 0

    /** 通过 scene_id 列直接删除总结（不依赖 room_dialogue_history 子查询，适用于对话记录已先被删除的场景） */
    suspend fun deleteBySceneIdColumn(sceneId: String): Boolean =
        dao.deleteBySceneIdColumn(sceneId) > 0

    suspend fun deleteById(id: String): Boolean = dao.deleteById(id) > 0

    suspend fun deleteByRoomHistoryId(roomHistoryId: String): Boolean =
        dao.deleteByRoomHistoryId(roomHistoryId) > 0

    suspend fun markBatchAsRefined(ids: List<String>): Int = dao.markAsRefined(ids)

    suspend fun getLatestByRoomAndUser(
        roomId: String,
        userId: String,
        sceneId: String? = null
    ) = dao.getLatestByRoomAndUser(roomId, userId, sceneId)

    suspend fun updateSummary(entity: RoomDialogueHistorySummaryEntity) {
        dao.update(entity)
    }
}