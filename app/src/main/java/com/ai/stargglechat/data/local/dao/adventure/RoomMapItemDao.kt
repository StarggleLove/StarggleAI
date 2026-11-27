package com.ai.stargglechat.data.local.dao.adventure

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import com.ai.stargglechat.data.local.entity.adventure.RoomMapItemEntity

@Dao
interface RoomMapItemDao {

    @Query("SELECT * FROM room_map_item WHERE item_id = :itemId")
    suspend fun getById(itemId: String): RoomMapItemEntity?

    @Query("""
        SELECT * FROM room_map_item
        WHERE (:roomId IS NULL OR room_id = :roomId)
          AND (:mapId IS NULL OR map_id = :mapId)
          AND (:itemName IS NULL OR item_name LIKE '%' || :itemName || '%')
        ORDER BY item_name ASC
        LIMIT :limit OFFSET :offset
    """)
    suspend fun getAll(
        roomId: String? = null,
        mapId: String? = null,
        itemName: String? = null,
        limit: Int = 100,
        offset: Int = 0
    ): List<RoomMapItemEntity>

    @Query("SELECT * FROM room_map_item WHERE room_id = :roomId ORDER BY item_name ASC")
    suspend fun getByRoomId(roomId: String): List<RoomMapItemEntity>

    @Query("SELECT * FROM room_map_item WHERE map_id = :mapId ORDER BY item_name ASC")
    suspend fun getByMapId(mapId: String): List<RoomMapItemEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(entity: RoomMapItemEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAll(entities: List<RoomMapItemEntity>)

    @Update
    suspend fun update(entity: RoomMapItemEntity)

    @Query("DELETE FROM room_map_item WHERE item_id = :itemId")
    suspend fun deleteById(itemId: String): Int

    @Query("DELETE FROM room_map_item WHERE room_id = :roomId")
    suspend fun deleteByRoomId(roomId: String): Int

    @Query("SELECT COUNT(*) FROM room_map_item WHERE (:roomId IS NULL OR room_id = :roomId)")
    suspend fun count(roomId: String? = null): Int
}
