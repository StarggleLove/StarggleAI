package com.ai.stargglechat.data.repository.adventure

import com.ai.stargglechat.data.util.SnowflakeIdGenerator
import com.ai.stargglechat.data.local.dao.adventure.RoomMapDao
import com.ai.stargglechat.data.local.entity.adventure.RoomMapEntity

class RoomMapRepository(private val dao: RoomMapDao) {
    private val snowflakeIdGenerator = SnowflakeIdGenerator(datacenterId = 0, workerId = 0)

    suspend fun getById(mapId: String) = dao.getById(mapId)

    suspend fun getAll(
        roomId: String? = null,
        parentMapId: String? = null,
        mapLevel: Int? = null,
        mapName: String? = null,
        sceneId: String? = null,
        limit: Int = 100,
        offset: Int = 0
    ): List<RoomMapEntity> = dao.getAll(roomId, parentMapId, mapLevel, mapName, sceneId, limit, offset)

    suspend fun getByRoomId(roomId: String): List<RoomMapEntity> = dao.getByRoomId(roomId)

    suspend fun getByRoomAndScene(roomId: String, sceneId: String): List<RoomMapEntity> =
        dao.getByRoomAndScene(roomId, sceneId)

    suspend fun getByParentMapId(parentMapId: String): List<RoomMapEntity> = dao.getByParentMapId(parentMapId)

    suspend fun create(entity: RoomMapEntity): RoomMapEntity {
        val final = if (entity.mapId.isBlank()) entity.copy(mapId = snowflakeIdGenerator.nextIdString()) else entity
        dao.insert(final)
        return final
    }

    suspend fun save(entity: RoomMapEntity) = dao.insert(entity)

    suspend fun saveAll(entities: List<RoomMapEntity>) = dao.insertAll(entities)

    suspend fun update(entity: RoomMapEntity) = dao.update(entity)

    suspend fun deleteById(mapId: String): Boolean = dao.deleteById(mapId) > 0

    suspend fun deleteByRoomId(roomId: String): Int = dao.deleteByRoomId(roomId)

    suspend fun deleteByRoomAndScene(roomId: String, sceneId: String): Int =
        dao.deleteByRoomAndScene(roomId, sceneId)

    suspend fun count(roomId: String? = null): Int = dao.count(roomId)
}
