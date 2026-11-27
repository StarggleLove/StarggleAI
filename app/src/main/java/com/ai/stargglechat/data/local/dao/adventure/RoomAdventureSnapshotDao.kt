package com.ai.stargglechat.data.local.dao.adventure

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.ai.stargglechat.data.local.entity.adventure.RoomAdventureSnapshotEntity

/**
 * 冒险模式回合快照 DAO
 */
@Dao
interface RoomAdventureSnapshotDao {

    @Query("SELECT * FROM room_adventure_snapshot WHERE snapshot_id = :snapshotId")
    suspend fun getById(snapshotId: String): RoomAdventureSnapshotEntity?

    @Query("""
        SELECT * FROM room_adventure_snapshot
        WHERE (:userId IS NULL OR user_id = :userId)
          AND (:roomId IS NULL OR room_id = :roomId)
          AND (:sceneId IS NULL OR scene_id = :sceneId)
        ORDER BY updated_at DESC
        LIMIT :limit OFFSET :offset
    """)
    suspend fun getByUserRoomScene(
        userId: String? = null,
        roomId: String? = null,
        sceneId: String? = null,
        limit: Int = 100,
        offset: Int = 0
    ): List<RoomAdventureSnapshotEntity>

    @Query("""
        SELECT * FROM room_adventure_snapshot
        WHERE user_id = :userId AND room_id = :roomId AND scene_id = :sceneId
        ORDER BY turn_sequence DESC
        LIMIT 1
    """)
    suspend fun getLatest(userId: String, roomId: String, sceneId: String): RoomAdventureSnapshotEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(entity: RoomAdventureSnapshotEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAll(entities: List<RoomAdventureSnapshotEntity>)

    @Query("DELETE FROM room_adventure_snapshot WHERE snapshot_id = :snapshotId")
    suspend fun deleteById(snapshotId: String): Int

    @Query("DELETE FROM room_adventure_snapshot WHERE user_id = :userId AND room_id = :roomId AND scene_id = :sceneId")
    suspend fun deleteByUserRoomScene(userId: String, roomId: String, sceneId: String): Int

    @Query("""
        DELETE FROM room_adventure_snapshot
        WHERE user_id = :userId AND room_id = :roomId AND scene_id = :sceneId
          AND turn_sequence > :turnSequence
    """)
    suspend fun deleteNewerThan(userId: String, roomId: String, sceneId: String, turnSequence: Int): Int

    @Query("""
        DELETE FROM room_adventure_snapshot
        WHERE user_id = :userId AND room_id = :roomId AND scene_id = :sceneId
          AND snapshot_id NOT IN (
              SELECT snapshot_id FROM room_adventure_snapshot
              WHERE user_id = :userId AND room_id = :roomId AND scene_id = :sceneId
              ORDER BY turn_sequence DESC
              LIMIT :keepCount
          )
    """)
    suspend fun deleteExcessSnapshots(userId: String, roomId: String, sceneId: String, keepCount: Int): Int

    @Query("""
        SELECT COUNT(*) FROM room_adventure_snapshot
        WHERE (:userId IS NULL OR user_id = :userId)
          AND (:roomId IS NULL OR room_id = :roomId)
          AND (:sceneId IS NULL OR scene_id = :sceneId)
    """)
    suspend fun count(userId: String? = null, roomId: String? = null, sceneId: String? = null): Int
}
