package com.ai.stargglechat.data.repository.adventure

import com.ai.stargglechat.data.util.SnowflakeIdGenerator
import com.ai.stargglechat.data.local.dao.adventure.RoomMapPowerDao
import com.ai.stargglechat.data.local.entity.adventure.RoomMapPowerEntity

class RoomMapPowerRepository(private val dao: RoomMapPowerDao) {
    private val snowflakeIdGenerator = SnowflakeIdGenerator(datacenterId = 0, workerId = 0)

    suspend fun getById(powerId: String) = dao.getById(powerId)

    suspend fun getAll(
        roomId: String? = null,
        mapId: String? = null,
        powerLevel: Int? = null,
        powerName: String? = null,
        limit: Int = 100,
        offset: Int = 0
    ): List<RoomMapPowerEntity> = dao.getAll(roomId, mapId, powerLevel, powerName, limit, offset)

    suspend fun getByRoomId(roomId: String): List<RoomMapPowerEntity> = dao.getByRoomId(roomId)

    suspend fun getByMapId(mapId: String): List<RoomMapPowerEntity> = dao.getByMapId(mapId)

    suspend fun create(entity: RoomMapPowerEntity): RoomMapPowerEntity {
        val final = if (entity.powerId.isBlank()) entity.copy(powerId = snowflakeIdGenerator.nextIdString()) else entity
        dao.insert(final)
        return final
    }

    suspend fun save(entity: RoomMapPowerEntity) = dao.insert(entity)

    suspend fun saveAll(entities: List<RoomMapPowerEntity>) = dao.insertAll(entities)

    suspend fun update(entity: RoomMapPowerEntity) = dao.update(entity)

    suspend fun deleteById(powerId: String): Boolean = dao.deleteById(powerId) > 0

    suspend fun deleteByRoomId(roomId: String): Int = dao.deleteByRoomId(roomId)

    suspend fun count(roomId: String? = null): Int = dao.count(roomId)
}
