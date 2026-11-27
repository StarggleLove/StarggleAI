package com.ai.stargglechat.data.local.dao.adventure

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import com.ai.stargglechat.data.local.entity.adventure.RoomMonsterSceneStateEntity

@Dao
interface RoomMonsterSceneStateDao {

    @Query("SELECT * FROM room_monster_scene_state WHERE monster_id = :monsterId AND room_id = :roomId AND scene_id = :sceneId")
    suspend fun getByMonsterAndScene(monsterId: String, roomId: String, sceneId: String): RoomMonsterSceneStateEntity?

    @Query("SELECT * FROM room_monster_scene_state WHERE room_id = :roomId AND scene_id = :sceneId")
    suspend fun getByRoomAndScene(roomId: String, sceneId: String): List<RoomMonsterSceneStateEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(entity: RoomMonsterSceneStateEntity)

    @Update
    suspend fun update(entity: RoomMonsterSceneStateEntity)

    @Query("DELETE FROM room_monster_scene_state WHERE monster_id = :monsterId AND room_id = :roomId AND scene_id = :sceneId")
    suspend fun deleteByPK(monsterId: String, roomId: String, sceneId: String): Int

    @Query("DELETE FROM room_monster_scene_state WHERE room_id = :roomId AND scene_id = :sceneId")
    suspend fun deleteByRoomAndScene(roomId: String, sceneId: String): Int

    @Query("DELETE FROM room_monster_scene_state WHERE room_id = :roomId")
    suspend fun deleteByRoomId(roomId: String): Int
}
