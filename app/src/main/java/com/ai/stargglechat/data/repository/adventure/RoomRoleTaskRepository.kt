package com.ai.stargglechat.data.repository.adventure

import com.ai.stargglechat.data.util.SnowflakeIdGenerator
import com.ai.stargglechat.data.local.dao.adventure.RoomRoleTaskDao
import com.ai.stargglechat.data.local.entity.adventure.RoomRoleTaskEntity

class RoomRoleTaskRepository(private val dao: RoomRoleTaskDao) {
    private val snowflakeIdGenerator = SnowflakeIdGenerator(datacenterId = 0, workerId = 0)

    suspend fun getById(taskId: String) = dao.getById(taskId)

    suspend fun getAll(
        roomId: String? = null,
        sceneId: String? = null,
        roleId: String? = null,
        taskName: String? = null,
        taskType: String? = null,
        limit: Int = 100,
        offset: Int = 0
    ): List<RoomRoleTaskEntity> = dao.getAll(roomId, sceneId, roleId, taskName, taskType, limit, offset)

    suspend fun getByRoleId(roleId: String): List<RoomRoleTaskEntity> = dao.getByRoleId(roleId)

    suspend fun getByRoomAndScene(roomId: String, sceneId: String): List<RoomRoleTaskEntity> =
        dao.getByRoomAndScene(roomId, sceneId)

    suspend fun create(entity: RoomRoleTaskEntity): RoomRoleTaskEntity {
        val final = if (entity.taskId.isBlank()) entity.copy(taskId = snowflakeIdGenerator.nextIdString()) else entity
        dao.insert(final)
        return final
    }

    suspend fun save(entity: RoomRoleTaskEntity) = dao.insert(entity)

    suspend fun saveAll(entities: List<RoomRoleTaskEntity>) = dao.insertAll(entities)

    suspend fun update(entity: RoomRoleTaskEntity) = dao.update(entity)

    suspend fun deleteById(taskId: String): Boolean = dao.deleteById(taskId) > 0

    suspend fun deleteByRoomId(roomId: String): Int = dao.deleteByRoomId(roomId)

    suspend fun deleteByRoomAndScene(roomId: String, sceneId: String): Int =
        dao.deleteByRoomAndScene(roomId, sceneId)

    suspend fun count(roomId: String? = null): Int = dao.count(roomId)

    suspend fun getDormantByRoomAndScene(roomId: String, sceneId: String): List<RoomRoleTaskEntity> =
        dao.getDormantByRoomAndScene(roomId, sceneId)

    suspend fun getByParentTaskId(parentTaskId: String): List<RoomRoleTaskEntity> =
        dao.getByParentTaskId(parentTaskId)
}
