package com.ai.stargglechat.data.repository.adventure

import com.ai.stargglechat.data.util.SnowflakeIdGenerator
import com.ai.stargglechat.data.local.dao.adventure.RoomMapEquipDao
import com.ai.stargglechat.data.local.entity.adventure.RoomMapEquipEntity

class RoomMapEquipRepository(private val dao: RoomMapEquipDao) {
    private val snowflakeIdGenerator = SnowflakeIdGenerator(datacenterId = 0, workerId = 0)

    suspend fun getById(equipId: String) = dao.getById(equipId)

    suspend fun getAll(
        roomId: String? = null,
        mapId: String? = null,
        equipName: String? = null,
        limit: Int = 100,
        offset: Int = 0
    ): List<RoomMapEquipEntity> = dao.getAll(roomId, mapId, equipName, limit, offset)

    suspend fun getByRoomId(roomId: String): List<RoomMapEquipEntity> = dao.getByRoomId(roomId)

    suspend fun getByMapId(mapId: String): List<RoomMapEquipEntity> = dao.getByMapId(mapId)

    suspend fun create(entity: RoomMapEquipEntity): RoomMapEquipEntity {
        val final = if (entity.equipId.isBlank()) entity.copy(equipId = snowflakeIdGenerator.nextIdString()) else entity
        dao.insert(final)
        return final
    }

    suspend fun save(entity: RoomMapEquipEntity) = dao.insert(entity)

    suspend fun saveAll(entities: List<RoomMapEquipEntity>) = dao.insertAll(entities)

    suspend fun update(entity: RoomMapEquipEntity) = dao.update(entity)

    suspend fun deleteById(equipId: String): Boolean = dao.deleteById(equipId) > 0

    suspend fun deleteByRoomId(roomId: String): Int = dao.deleteByRoomId(roomId)

    suspend fun count(roomId: String? = null): Int = dao.count(roomId)
}
