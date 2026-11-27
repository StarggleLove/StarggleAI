package com.ai.stargglechat.data.repository.adventure

import com.ai.stargglechat.data.util.SnowflakeIdGenerator
import com.ai.stargglechat.data.local.dao.adventure.RoomMapItemDao
import com.ai.stargglechat.data.local.entity.adventure.RoomMapItemEntity

class RoomMapItemRepository(private val dao: RoomMapItemDao) {
    private val snowflakeIdGenerator = SnowflakeIdGenerator(datacenterId = 0, workerId = 0)

    suspend fun getById(itemId: String) = dao.getById(itemId)

    suspend fun getAll(
        roomId: String? = null,
        mapId: String? = null,
        itemName: String? = null,
        limit: Int = 100,
        offset: Int = 0
    ): List<RoomMapItemEntity> = dao.getAll(roomId, mapId, itemName, limit, offset)

    suspend fun getByRoomId(roomId: String): List<RoomMapItemEntity> = dao.getByRoomId(roomId)

    suspend fun getByMapId(mapId: String): List<RoomMapItemEntity> = dao.getByMapId(mapId)

    suspend fun create(entity: RoomMapItemEntity): RoomMapItemEntity {
        val final = if (entity.itemId.isBlank()) entity.copy(itemId = snowflakeIdGenerator.nextIdString()) else entity
        dao.insert(final)
        return final
    }

    suspend fun save(entity: RoomMapItemEntity) = dao.insert(entity)

    suspend fun saveAll(entities: List<RoomMapItemEntity>) = dao.insertAll(entities)

    suspend fun update(entity: RoomMapItemEntity) = dao.update(entity)

    suspend fun deleteById(itemId: String): Boolean = dao.deleteById(itemId) > 0

    suspend fun deleteByRoomId(roomId: String): Int = dao.deleteByRoomId(roomId)

    suspend fun count(roomId: String? = null): Int = dao.count(roomId)
}
