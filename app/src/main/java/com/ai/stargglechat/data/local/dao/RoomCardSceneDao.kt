// data/local/dao/RoomCardSceneDao.kt
package com.ai.stargglechat.data.local.dao

import androidx.room.*
import com.ai.stargglechat.data.local.entity.RoomCardSceneEntity

@Dao
interface RoomCardSceneDao {

    @Query("SELECT * FROM room_card_scene WHERE scene_id = :sceneId")
    suspend fun getById(sceneId: String): RoomCardSceneEntity?

    @Query("SELECT * FROM room_card_scene WHERE user_id = :userId AND room_id = :roomId")
    suspend fun getByUserAndRoom(userId: String, roomId: String): RoomCardSceneEntity?

    @Query("SELECT scene_id FROM room_card_scene WHERE user_id = :userId AND room_id = :roomId ORDER BY scene_id ASC LIMIT 1")
    suspend fun getMinSceneId(userId: String, roomId: String): String?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(scene: RoomCardSceneEntity)

    @Update
    suspend fun update(scene: RoomCardSceneEntity)

    @Query("DELETE FROM room_card_scene WHERE scene_id = :sceneId")
    suspend fun deleteById(sceneId: String): Int

    @Query("DELETE FROM room_card_scene WHERE scene_id = :sceneId AND user_id = :userId AND room_id = :roomId")
    suspend fun deleteBySceneUserRoom(sceneId: String, userId: String, roomId: String): Int

    @Query("DELETE FROM room_card_scene WHERE room_id = :roomId AND user_id = :userId")
    suspend fun deleteByRoomAndUser(roomId: String, userId: String): Int

    @Query("SELECT * FROM room_card_scene WHERE room_id = :roomId")
    suspend fun getByRoomId(roomId: String): List<RoomCardSceneEntity>
}
