//package com.ai.stargglechat.data.local.dao
//
//import androidx.room.Dao
//import androidx.room.Insert
//import androidx.room.OnConflictStrategy
//import androidx.room.Query
//import androidx.room.Update
//import com.ai.stargglechat.data.local.entity.RoomMemberSceneDataEntity
//
//@Dao
//interface RoomMemberSceneDataDao {
//
//    @Query("SELECT * FROM room_member_scene_data WHERE scene_id = :sceneId AND room_id = :roomId AND role_id = :roleId")
//    suspend fun getByPK(sceneId: String, roomId: String, roleId: String): RoomMemberSceneDataEntity?
//
//    @Query("SELECT * FROM room_member_scene_data WHERE user_id = :userId")
//    suspend fun getByUserId(userId: String): List<RoomMemberSceneDataEntity>
//
//    @Query("SELECT * FROM room_member_scene_data WHERE room_id = :roomId")
//    suspend fun getByRoomId(roomId: String): List<RoomMemberSceneDataEntity>
//
//    @Query("SELECT * FROM room_member_scene_data WHERE scene_id = :sceneId")
//    suspend fun getBySceneId(sceneId: String): List<RoomMemberSceneDataEntity>
//
//    @Insert(onConflict = OnConflictStrategy.REPLACE)
//    suspend fun insert(entity: RoomMemberSceneDataEntity)
//
//    @Insert(onConflict = OnConflictStrategy.REPLACE)
//    suspend fun insertAll(entities: List<RoomMemberSceneDataEntity>)
//
//    @Update
//    suspend fun update(entity: RoomMemberSceneDataEntity)
//
//    @Query("DELETE FROM room_member_scene_data WHERE scene_id = :sceneId AND room_id = :roomId AND role_id = :roleId")
//    suspend fun deleteByPK(sceneId: String, roomId: String, roleId: String): Int
//
//    @Query("DELETE FROM room_member_scene_data WHERE room_id = :roomId")
//    suspend fun deleteByRoomId(roomId: String): Int
//
//    @Query("DELETE FROM room_member_scene_data WHERE room_id = :roomId AND role_id = :roleId")
//    suspend fun deleteByRoomAndRole(roomId: String, roleId: String): Int
//
//    @Query("DELETE FROM room_member_scene_data WHERE room_id = :roomId AND scene_id = :sceneId")
//    suspend fun deleteByRoomAndScene(roomId: String, sceneId: String): Int
//}
