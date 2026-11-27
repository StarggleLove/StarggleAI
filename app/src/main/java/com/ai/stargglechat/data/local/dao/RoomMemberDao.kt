// data/local/dao/RoomMemberDao.kt
package com.ai.stargglechat.data.local.dao

import androidx.room.*
import com.ai.stargglechat.data.local.entity.RoomMemberEntity

@Dao
interface RoomMemberDao {

    @Query("SELECT * FROM room_members WHERE room_id = :roomId")
    suspend fun getByRoomId(roomId: String): List<RoomMemberEntity>

    @Query("SELECT * FROM room_members WHERE room_id = :roomId AND role_id = :roleId")
    suspend fun getByRoomAndRole(roomId: String, roleId: String): RoomMemberEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(member: RoomMemberEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAll(members: List<RoomMemberEntity>)

    @Update
    suspend fun update(member: RoomMemberEntity)

    /**
     * 更新角色名称、头像等字段（通过复合主键定位）
     */
    @Query("""
        UPDATE room_members
        SET role_name = :roleName,
            role_head_img = :roleHeadImg,
            updated_at = :timestamp
        WHERE room_id = :roomId AND role_id = :roleId
    """)
    suspend fun updateMemberInfo(
        roomId: String,
        roleId: String,
        roleName: String,
        roleHeadImg: String,
        timestamp: Long = System.currentTimeMillis()
    ): Int

    @Query("DELETE FROM room_members WHERE room_id = :roomId AND role_id = :roleId")
    suspend fun deleteMember(roomId: String, roleId: String): Int

    @Query("DELETE FROM room_members WHERE room_id = :roomId")
    suspend fun deleteByRoom(roomId: String): Int

    @Query("SELECT COUNT(*) FROM room_members WHERE room_id = :roomId")
    suspend fun countByRoom(roomId: String): Int

    /**
     * 根据角色ID更新所有房间中该角色的头像
     */
    @Query("""
        UPDATE room_members
        SET role_head_img = :newHeadImg,
            updated_at = :timestamp
        WHERE role_id = :roleId
    """)
    suspend fun updateRoleHeadImgByRoleId(
        roleId: String,
        newHeadImg: String,
        timestamp: Long = System.currentTimeMillis()
    ): Int

    /**
     * 根据角色ID更新所有房间中该角色的名称
     */
    @Query("""
        UPDATE room_members
        SET role_name = :newName,
            updated_at = :timestamp
        WHERE role_id = :roleId
    """)
    suspend fun updateRoleNameByRoleId(
        roleId: String,
        newName: String,
        timestamp: Long = System.currentTimeMillis()
    ): Int
}