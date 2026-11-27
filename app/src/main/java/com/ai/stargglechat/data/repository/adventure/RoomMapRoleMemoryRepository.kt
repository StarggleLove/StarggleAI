package com.ai.stargglechat.data.repository.adventure

import com.ai.stargglechat.data.util.SnowflakeIdGenerator
import com.ai.stargglechat.data.local.dao.adventure.RoomMapRoleMemoryDao
import com.ai.stargglechat.data.local.entity.adventure.RoomMapRoleMemoryEntity

class RoomMapRoleMemoryRepository(private val dao: RoomMapRoleMemoryDao) {
    private val snowflakeIdGenerator = SnowflakeIdGenerator(datacenterId = 0, workerId = 0)

    suspend fun getById(roleMemoryId: String) = dao.getById(roleMemoryId)

    suspend fun getByRoleId(roleId: String): List<RoomMapRoleMemoryEntity> = dao.getByRoleId(roleId)

    suspend fun getByHistoryIds(historyIds: List<Int>): List<RoomMapRoleMemoryEntity> =
        dao.getByHistoryIds(historyIds)

    suspend fun getByRoomAndScene(roomId: String, sceneId: String): List<RoomMapRoleMemoryEntity> =
        dao.getByRoomAndScene(roomId, sceneId)

    suspend fun create(entity: RoomMapRoleMemoryEntity): RoomMapRoleMemoryEntity {
        val final = if (entity.roleMemoryId.isBlank())
            entity.copy(roleMemoryId = snowflakeIdGenerator.nextIdString())
        else entity
        dao.insert(final)
        return final
    }

    suspend fun saveAll(entities: List<RoomMapRoleMemoryEntity>) = dao.insertAll(entities)

    suspend fun deleteById(roleMemoryId: String): Boolean = dao.deleteById(roleMemoryId) > 0

    suspend fun deleteByRoleId(roleId: String): Int = dao.deleteByRoleId(roleId)

    suspend fun deleteByRoomId(roomId: String): Int = dao.deleteByRoomId(roomId)

    suspend fun deleteByRoomAndScene(roomId: String, sceneId: String): Int =
        dao.deleteByRoomAndScene(roomId, sceneId)

    suspend fun deleteByRoleIdAndHistoryId(roleId: String, historyId: Int): Int =
        dao.deleteByRoleIdAndHistoryId(roleId, historyId)

    /** 按 history_id 删除关联记忆（用于撤回时级联清理） */
    suspend fun deleteByHistoryId(historyId: Int): Int =
        dao.deleteByHistoryId(historyId)

    /** 获取 (roomId, sceneId) 下交互次数最多的 Top-N roleId 列表 */
    suspend fun getTopActiveRoleIds(roomId: String, sceneId: String, limit: Int): List<String> =
        dao.getTopActiveRoleIds(roomId, sceneId, limit)
}
