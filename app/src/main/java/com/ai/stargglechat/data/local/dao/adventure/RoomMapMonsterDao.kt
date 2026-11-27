package com.ai.stargglechat.data.local.dao.adventure

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import com.ai.stargglechat.data.local.entity.adventure.RoomMapMonsterEntity

@Dao
interface RoomMapMonsterDao {

    @Query("SELECT * FROM room_map_monster WHERE monster_id = :monsterId")
    suspend fun getById(monsterId: String): RoomMapMonsterEntity?

    @Query("""
        SELECT * FROM room_map_monster
        WHERE (:roomId IS NULL OR room_id = :roomId)
          AND (:mapId IS NULL OR map_id = :mapId)
          AND (:monsterType IS NULL OR monster_type = :monsterType)
          AND (:monsterName IS NULL OR monster_name LIKE '%' || :monsterName || '%')
        ORDER BY monster_name ASC
        LIMIT :limit OFFSET :offset
    """)
    suspend fun getAll(
        roomId: String? = null,
        mapId: String? = null,
        monsterType: String? = null,
        monsterName: String? = null,
        limit: Int = 100,
        offset: Int = 0
    ): List<RoomMapMonsterEntity>

    @Query("SELECT * FROM room_map_monster WHERE room_id = :roomId ORDER BY monster_name ASC")
    suspend fun getByRoomId(roomId: String): List<RoomMapMonsterEntity>

    @Query("SELECT * FROM room_map_monster WHERE map_id = :mapId ORDER BY monster_name ASC")
    suspend fun getByMapId(mapId: String): List<RoomMapMonsterEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(entity: RoomMapMonsterEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAll(entities: List<RoomMapMonsterEntity>)

    @Update
    suspend fun update(entity: RoomMapMonsterEntity)

    @Query("DELETE FROM room_map_monster WHERE monster_id = :monsterId")
    suspend fun deleteById(monsterId: String): Int

    @Query("DELETE FROM room_map_monster WHERE room_id = :roomId")
    suspend fun deleteByRoomId(roomId: String): Int

    @Query("SELECT COUNT(*) FROM room_map_monster WHERE (:roomId IS NULL OR room_id = :roomId)")
    suspend fun count(roomId: String? = null): Int
}
