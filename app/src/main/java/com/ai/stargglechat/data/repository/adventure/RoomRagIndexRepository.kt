package com.ai.stargglechat.data.repository.adventure

import com.ai.stargglechat.data.util.SnowflakeIdGenerator
import com.ai.stargglechat.data.local.dao.adventure.RoomRagIndexDao
import com.ai.stargglechat.data.local.entity.adventure.RoomRagIndexEntity

class RoomRagIndexRepository(private val dao: RoomRagIndexDao) {
    private val snowflakeIdGenerator = SnowflakeIdGenerator(datacenterId = 0, workerId = 0)

    suspend fun getById(chunkId: String) = dao.getById(chunkId)

    suspend fun getAllByRoomAndScene(roomId: String, sceneId: String): List<RoomRagIndexEntity> =
        dao.getAllByRoomAndScene(roomId, sceneId)

    suspend fun getRecentByRoomAndScene(roomId: String, sceneId: String, limit: Int = 100): List<RoomRagIndexEntity> =
        dao.getRecentByRoomAndScene(roomId, sceneId, limit)

    suspend fun getByKeywordPreFilter(
        roomId: String, sceneId: String,
        npcFilter: String, itemFilter: String,
        locationFilter: String, keywordFilter: String,
        limit: Int = 80
    ): List<RoomRagIndexEntity> =
        dao.getByKeywordPreFilter(roomId, sceneId, npcFilter, itemFilter, locationFilter, keywordFilter, limit)

    suspend fun create(entity: RoomRagIndexEntity): RoomRagIndexEntity {
        val final = if (entity.chunkId.isBlank())
            entity.copy(chunkId = snowflakeIdGenerator.nextIdString())
        else entity
        dao.insert(final)
        return final
    }

    suspend fun saveAll(entities: List<RoomRagIndexEntity>) {
        val finalized = entities.map { entity ->
            if (entity.chunkId.isBlank()) entity.copy(chunkId = snowflakeIdGenerator.nextIdString())
            else entity
        }
        dao.insertAll(finalized)
    }

    suspend fun deleteByHistoryId(roomHistoryId: Int): Int =
        dao.deleteByHistoryId(roomHistoryId)

    suspend fun deleteByRoomAndScene(roomId: String, sceneId: String): Int =
        dao.deleteByRoomAndScene(roomId, sceneId)
}
