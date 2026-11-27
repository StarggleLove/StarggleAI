// data/repository/adventure/EntityEventMemoryRepository.kt
package com.ai.stargglechat.data.repository.adventure

import com.ai.stargglechat.data.local.dao.adventure.EntityEventMemoryDao
import com.ai.stargglechat.data.local.entity.adventure.EntityEventMemoryEntity
import com.ai.stargglechat.data.util.SnowflakeIdGenerator

/**
 * 实体事件记忆仓库，封装 [EntityEventMemoryDao] 的数据访问。
 *
 * 用于 [recall_memory] 工具的事实性回溯查询，按实体名精确检索历史事件。
 */
class EntityEventMemoryRepository(private val dao: EntityEventMemoryDao) {
    private val snowflakeIdGenerator = SnowflakeIdGenerator(datacenterId = 0, workerId = 0)

    /**
     * 按实体名获取最近事件（核心查询，用于 recall_memory 工具）。
     *
     * @param roomId 房间 ID
     * @param sceneId 场景 ID
     * @param entityName 实体名称
     * @param limit 最大返回条数
     */
    suspend fun getEventsByEntityName(
        roomId: String, sceneId: String, entityName: String, limit: Int = 20
    ): List<EntityEventMemoryEntity> =
        dao.getByEntity(roomId, sceneId, entityName, limit)

    /**
     * 批量按实体名获取事件。
     */
    suspend fun getEventsByEntityNames(
        roomId: String, sceneId: String, entityNames: List<String>, limit: Int = 40
    ): List<EntityEventMemoryEntity> =
        dao.getByEntities(roomId, sceneId, entityNames, limit)

    /**
     * 保存事件列表（幂等覆盖写入前由调用方先 deleteByHistoryId）。
     */
    suspend fun saveEvents(entities: List<EntityEventMemoryEntity>) {
        val finalized = entities.map { entity ->
            if (entity.eventId.isBlank()) entity.copy(eventId = snowflakeIdGenerator.nextIdString())
            else entity
        }
        dao.insertAll(finalized)
    }

    /**
     * 按 roomHistoryId 删除（覆盖写入前清理旧数据）。
     */
    suspend fun deleteByHistoryId(roomHistoryId: Int): Int =
        dao.deleteByHistoryId(roomHistoryId)

    /**
     * 按房间+场景清理所有实体事件记忆。
     */
    suspend fun deleteByRoomAndScene(roomId: String, sceneId: String): Int =
        dao.deleteByRoomAndScene(roomId, sceneId)
}
