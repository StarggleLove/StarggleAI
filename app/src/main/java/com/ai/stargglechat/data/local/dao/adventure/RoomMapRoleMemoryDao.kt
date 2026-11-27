package com.ai.stargglechat.data.local.dao.adventure

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.ai.stargglechat.data.local.entity.adventure.RoomMapRoleMemoryEntity

@Dao
interface RoomMapRoleMemoryDao {

    @Query("SELECT * FROM room_map_role_memory WHERE role_memory_id = :roleMemoryId")
    suspend fun getById(roleMemoryId: String): RoomMapRoleMemoryEntity?

    @Query("SELECT * FROM room_map_role_memory WHERE role_id = :roleId ORDER BY created_at ASC")
    suspend fun getByRoleId(roleId: String): List<RoomMapRoleMemoryEntity>

    @Query("SELECT * FROM room_map_role_memory WHERE history_id IN (:historyIds) ORDER BY created_at ASC")
    suspend fun getByHistoryIds(historyIds: List<Int>): List<RoomMapRoleMemoryEntity>

    @Query("SELECT * FROM room_map_role_memory WHERE room_id = :roomId AND scene_id = :sceneId ORDER BY created_at ASC")
    suspend fun getByRoomAndScene(roomId: String, sceneId: String): List<RoomMapRoleMemoryEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(entity: RoomMapRoleMemoryEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAll(entities: List<RoomMapRoleMemoryEntity>)

    @Query("DELETE FROM room_map_role_memory WHERE role_memory_id = :roleMemoryId")
    suspend fun deleteById(roleMemoryId: String): Int

    @Query("DELETE FROM room_map_role_memory WHERE role_id = :roleId")
    suspend fun deleteByRoleId(roleId: String): Int

    @Query("DELETE FROM room_map_role_memory WHERE room_id = :roomId")
    suspend fun deleteByRoomId(roomId: String): Int

    @Query("DELETE FROM room_map_role_memory WHERE room_id = :roomId AND scene_id = :sceneId")
    suspend fun deleteByRoomAndScene(roomId: String, sceneId: String): Int

    @Query("DELETE FROM room_map_role_memory WHERE role_id = :roleId AND history_id = :historyId")
    suspend fun deleteByRoleIdAndHistoryId(roleId: String, historyId: Int): Int

    /** 按 history_id 删除关联记忆（用于撤回时级联清理） */
    @Query("DELETE FROM room_map_role_memory WHERE history_id = :historyId")
    suspend fun deleteByHistoryId(historyId: Int): Int

    /**
     * 按 (roomId, sceneId) 统计每个 NPC 的交互记忆条数，降序取 Top-N。
     * 返回 roleId 列表，用于 [buildSceneNpcSummary] 限制 NPC 展示数量。
     */
    @Query("""
        SELECT role_id FROM room_map_role_memory
        WHERE room_id = :roomId AND scene_id = :sceneId
        GROUP BY role_id
        ORDER BY COUNT(*) DESC
        LIMIT :limit
    """)
    suspend fun getTopActiveRoleIds(roomId: String, sceneId: String, limit: Int): List<String>
}
