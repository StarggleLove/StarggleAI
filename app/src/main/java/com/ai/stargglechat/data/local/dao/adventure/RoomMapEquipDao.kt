package com.ai.stargglechat.data.local.dao.adventure

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import com.ai.stargglechat.data.local.entity.adventure.RoomMapEquipEntity

@Dao
interface RoomMapEquipDao {

    @Query("SELECT * FROM room_map_equip WHERE equip_id = :equipId")
    suspend fun getById(equipId: String): RoomMapEquipEntity?

    @Query("""
        SELECT * FROM room_map_equip
        WHERE (:roomId IS NULL OR room_id = :roomId)
          AND (:mapId IS NULL OR map_id = :mapId)
          AND (:equipName IS NULL OR equip_name LIKE '%' || :equipName || '%')
        ORDER BY equip_name ASC
        LIMIT :limit OFFSET :offset
    """)
    suspend fun getAll(
        roomId: String? = null,
        mapId: String? = null,
        equipName: String? = null,
        limit: Int = 100,
        offset: Int = 0
    ): List<RoomMapEquipEntity>

    @Query("SELECT * FROM room_map_equip WHERE room_id = :roomId ORDER BY equip_name ASC")
    suspend fun getByRoomId(roomId: String): List<RoomMapEquipEntity>

    @Query("SELECT * FROM room_map_equip WHERE map_id = :mapId ORDER BY equip_name ASC")
    suspend fun getByMapId(mapId: String): List<RoomMapEquipEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(entity: RoomMapEquipEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAll(entities: List<RoomMapEquipEntity>)

    @Update
    suspend fun update(entity: RoomMapEquipEntity)

    @Query("DELETE FROM room_map_equip WHERE equip_id = :equipId")
    suspend fun deleteById(equipId: String): Int

    @Query("DELETE FROM room_map_equip WHERE room_id = :roomId")
    suspend fun deleteByRoomId(roomId: String): Int

    @Query("SELECT COUNT(*) FROM room_map_equip WHERE (:roomId IS NULL OR room_id = :roomId)")
    suspend fun count(roomId: String? = null): Int
}
