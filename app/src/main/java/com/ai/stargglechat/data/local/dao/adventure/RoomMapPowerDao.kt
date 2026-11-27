package com.ai.stargglechat.data.local.dao.adventure

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import com.ai.stargglechat.data.local.entity.adventure.RoomMapPowerEntity

@Dao
interface RoomMapPowerDao {

    @Query("SELECT * FROM room_map_power WHERE power_id = :powerId")
    suspend fun getById(powerId: String): RoomMapPowerEntity?

    @Query("""
        SELECT * FROM room_map_power
        WHERE (:roomId IS NULL OR room_id = :roomId)
          AND (:mapId IS NULL OR map_id = :mapId)
          AND (:powerLevel IS NULL OR power_level = :powerLevel)
          AND (:powerName IS NULL OR power_name LIKE '%' || :powerName || '%')
        ORDER BY power_level ASC
        LIMIT :limit OFFSET :offset
    """)
    suspend fun getAll(
        roomId: String? = null,
        mapId: String? = null,
        powerLevel: Int? = null,
        powerName: String? = null,
        limit: Int = 100,
        offset: Int = 0
    ): List<RoomMapPowerEntity>

    @Query("SELECT * FROM room_map_power WHERE room_id = :roomId ORDER BY power_level ASC")
    suspend fun getByRoomId(roomId: String): List<RoomMapPowerEntity>

    @Query("SELECT * FROM room_map_power WHERE map_id = :mapId ORDER BY power_level ASC")
    suspend fun getByMapId(mapId: String): List<RoomMapPowerEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(entity: RoomMapPowerEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAll(entities: List<RoomMapPowerEntity>)

    @Update
    suspend fun update(entity: RoomMapPowerEntity)

    @Query("DELETE FROM room_map_power WHERE power_id = :powerId")
    suspend fun deleteById(powerId: String): Int

    @Query("DELETE FROM room_map_power WHERE room_id = :roomId")
    suspend fun deleteByRoomId(roomId: String): Int

    @Query("SELECT COUNT(*) FROM room_map_power WHERE (:roomId IS NULL OR room_id = :roomId)")
    suspend fun count(roomId: String? = null): Int
}
