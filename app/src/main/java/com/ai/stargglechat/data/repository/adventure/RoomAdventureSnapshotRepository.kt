package com.ai.stargglechat.data.repository.adventure

import com.ai.stargglechat.data.util.SnowflakeIdGenerator
import com.ai.stargglechat.data.local.dao.adventure.RoomAdventureSnapshotDao
import com.ai.stargglechat.data.local.entity.adventure.RoomAdventureSnapshotEntity

/**
 * 冒险模式回合快照 Repository
 */
class RoomAdventureSnapshotRepository(private val dao: RoomAdventureSnapshotDao) {
    private val snowflakeIdGenerator = SnowflakeIdGenerator(datacenterId = 0, workerId = 0)

    suspend fun getById(snapshotId: String): RoomAdventureSnapshotEntity? = dao.getById(snapshotId)

    suspend fun getByUserRoomScene(
        userId: String? = null,
        roomId: String? = null,
        sceneId: String? = null,
        limit: Int = 100,
        offset: Int = 0
    ): List<RoomAdventureSnapshotEntity> = dao.getByUserRoomScene(userId, roomId, sceneId, limit, offset)

    suspend fun getLatest(userId: String, roomId: String, sceneId: String): RoomAdventureSnapshotEntity? =
        dao.getLatest(userId, roomId, sceneId)

    suspend fun create(entity: RoomAdventureSnapshotEntity): RoomAdventureSnapshotEntity {
        val final = if (entity.snapshotId.isBlank()) entity.copy(snapshotId = snowflakeIdGenerator.nextIdString()) else entity
        dao.insert(final)
        return final
    }

    suspend fun save(entity: RoomAdventureSnapshotEntity) = dao.insert(entity)

    suspend fun saveAll(entities: List<RoomAdventureSnapshotEntity>) = dao.insertAll(entities)

    suspend fun deleteById(snapshotId: String): Boolean = dao.deleteById(snapshotId) > 0

    suspend fun deleteByUserRoomScene(userId: String, roomId: String, sceneId: String): Boolean =
        dao.deleteByUserRoomScene(userId, roomId, sceneId) > 0

    suspend fun deleteNewerThan(userId: String, roomId: String, sceneId: String, turnSequence: Int): Boolean =
        dao.deleteNewerThan(userId, roomId, sceneId, turnSequence) > 0

    suspend fun deleteExcessSnapshots(userId: String, roomId: String, sceneId: String, keepCount: Int): Int =
        dao.deleteExcessSnapshots(userId, roomId, sceneId, keepCount)

    suspend fun count(userId: String? = null, roomId: String? = null, sceneId: String? = null): Int =
        dao.count(userId, roomId, sceneId)
}
