package com.ai.stargglechat.data.local.dao.adventure

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import com.ai.stargglechat.data.local.entity.adventure.RoomMapEntity

@Dao
interface RoomMapDao {

    @Query("SELECT * FROM room_map WHERE map_id = :mapId")
    suspend fun getById(mapId: String): RoomMapEntity?

    @Query("""
        SELECT * FROM room_map
        WHERE (:roomId IS NULL OR room_id = :roomId)
          AND (:parentMapId IS NULL OR parent_map_id = :parentMapId)
          AND (:mapLevel IS NULL OR map_level = :mapLevel)
          AND (:mapName IS NULL OR map_name LIKE '%' || :mapName || '%')
          AND (:sceneId IS NULL OR scene_id = :sceneId)
        ORDER BY map_level ASC, map_name ASC
        LIMIT :limit OFFSET :offset
    """)
    suspend fun getAll(
        roomId: String? = null,
        parentMapId: String? = null,
        mapLevel: Int? = null,
        mapName: String? = null,
        sceneId: String? = null,
        limit: Int = 100,
        offset: Int = 0
    ): List<RoomMapEntity>

    @Query("SELECT * FROM room_map WHERE room_id = :roomId AND scene_id = '' ORDER BY map_level ASC")
    suspend fun getByRoomId(roomId: String): List<RoomMapEntity>

    @Query("SELECT * FROM room_map WHERE room_id = :roomId AND scene_id = :sceneId ORDER BY map_level ASC")
    suspend fun getByRoomAndScene(roomId: String, sceneId: String): List<RoomMapEntity>

    @Query("SELECT * FROM room_map WHERE parent_map_id = :parentMapId")
    suspend fun getByParentMapId(parentMapId: String): List<RoomMapEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(entity: RoomMapEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAll(entities: List<RoomMapEntity>)

    @Update
    suspend fun update(entity: RoomMapEntity)

    @Query("DELETE FROM room_map WHERE map_id = :mapId")
    suspend fun deleteById(mapId: String): Int

    @Query("DELETE FROM room_map WHERE room_id = :roomId")
    suspend fun deleteByRoomId(roomId: String): Int

    @Query("DELETE FROM room_map WHERE room_id = :roomId AND scene_id = :sceneId")
    suspend fun deleteByRoomAndScene(roomId: String, sceneId: String): Int

    @Query("SELECT COUNT(*) FROM room_map WHERE (:roomId IS NULL OR room_id = :roomId)")
    suspend fun count(roomId: String? = null): Int
}
