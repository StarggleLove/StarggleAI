package com.ai.stargglechat.data.local.dao.adventure

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import com.ai.stargglechat.data.local.entity.adventure.RoomRoleTaskEntity

@Dao
interface RoomRoleTaskDao {

    @Query("SELECT * FROM room_role_task WHERE task_id = :taskId")
    suspend fun getById(taskId: String): RoomRoleTaskEntity?

    @Query("""
        SELECT * FROM room_role_task
        WHERE (:roomId IS NULL OR room_id = :roomId)
          AND (:sceneId IS NULL OR scene_id = :sceneId)
          AND (:roleId IS NULL OR role_id = :roleId)
          AND (:taskName IS NULL OR task_name LIKE '%' || :taskName || '%')
          AND (:taskType IS NULL OR task_type = :taskType)
        ORDER BY task_name ASC
        LIMIT :limit OFFSET :offset
    """)
    suspend fun getAll(
        roomId: String? = null,
        sceneId: String? = null,
        roleId: String? = null,
        taskName: String? = null,
        taskType: String? = null,
        limit: Int = 100,
        offset: Int = 0
    ): List<RoomRoleTaskEntity>

    @Query("SELECT * FROM room_role_task WHERE role_id = :roleId ORDER BY task_name ASC")
    suspend fun getByRoleId(roleId: String): List<RoomRoleTaskEntity>

    @Query("SELECT * FROM room_role_task WHERE room_id = :roomId AND scene_id = :sceneId")
    suspend fun getByRoomAndScene(roomId: String, sceneId: String): List<RoomRoleTaskEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(entity: RoomRoleTaskEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAll(entities: List<RoomRoleTaskEntity>)

    @Update
    suspend fun update(entity: RoomRoleTaskEntity)

    @Query("DELETE FROM room_role_task WHERE task_id = :taskId")
    suspend fun deleteById(taskId: String): Int

    @Query("DELETE FROM room_role_task WHERE room_id = :roomId")
    suspend fun deleteByRoomId(roomId: String): Int

    @Query("DELETE FROM room_role_task WHERE room_id = :roomId AND scene_id = :sceneId")
    suspend fun deleteByRoomAndScene(roomId: String, sceneId: String): Int

    @Query("SELECT COUNT(*) FROM room_role_task WHERE (:roomId IS NULL OR room_id = :roomId)")
    suspend fun count(roomId: String? = null): Int

    /** 查询 DORMANT 状态的任务（用于条件评估激活检查） */
    @Query("SELECT * FROM room_role_task WHERE room_id = :roomId AND scene_id = :sceneId AND task_status = 'DORMANT'")
    suspend fun getDormantByRoomAndScene(roomId: String, sceneId: String): List<RoomRoleTaskEntity>

    /** 按 parentTaskId 查找依赖子任务（用于链式激活） */
    @Query("SELECT * FROM room_role_task WHERE parent_task_id = :parentTaskId")
    suspend fun getByParentTaskId(parentTaskId: String): List<RoomRoleTaskEntity>
}
