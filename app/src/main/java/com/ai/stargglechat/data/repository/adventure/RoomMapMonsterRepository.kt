package com.ai.stargglechat.data.repository.adventure

import com.ai.stargglechat.data.util.SnowflakeIdGenerator
import com.ai.stargglechat.data.local.dao.adventure.RoomMapMonsterDao
import com.ai.stargglechat.data.local.entity.adventure.RoomMapMonsterEntity

class RoomMapMonsterRepository(private val dao: RoomMapMonsterDao) {
    private val snowflakeIdGenerator = SnowflakeIdGenerator(datacenterId = 0, workerId = 0)

    suspend fun getById(monsterId: String) = dao.getById(monsterId)

    suspend fun getAll(
        roomId: String? = null,
        mapId: String? = null,
        monsterType: String? = null,
        monsterName: String? = null,
        limit: Int = 100,
        offset: Int = 0
    ): List<RoomMapMonsterEntity> = dao.getAll(roomId, mapId, monsterType, monsterName, limit, offset)

    suspend fun getByRoomId(roomId: String): List<RoomMapMonsterEntity> = dao.getByRoomId(roomId)

    suspend fun getByMapId(mapId: String): List<RoomMapMonsterEntity> = dao.getByMapId(mapId)

    suspend fun create(entity: RoomMapMonsterEntity): RoomMapMonsterEntity {
        val final = if (entity.monsterId.isBlank()) entity.copy(monsterId = snowflakeIdGenerator.nextIdString()) else entity
        dao.insert(final)
        return final
    }

    suspend fun save(entity: RoomMapMonsterEntity) = dao.insert(entity)

    suspend fun saveAll(entities: List<RoomMapMonsterEntity>) = dao.insertAll(entities)

    suspend fun update(entity: RoomMapMonsterEntity) = dao.update(entity)

    suspend fun deleteById(monsterId: String): Boolean = dao.deleteById(monsterId) > 0

    suspend fun deleteByRoomId(roomId: String): Int = dao.deleteByRoomId(roomId)

    suspend fun count(roomId: String? = null): Int = dao.count(roomId)
}
