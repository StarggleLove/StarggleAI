// data/local/dao/RoleLiveStateDao.kt
package com.ai.stargglechat.data.local.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.ai.stargglechat.data.local.entity.RoleLiveStateEntity

@Dao
interface RoleLiveStateDao {

    /** 按作用域取当前状态行（role_id + user_id + scene_id 唯一一行） */
    @Query("""
        SELECT * FROM role_live_state
        WHERE role_id = :roleId AND user_id = :userId AND scene_id = :sceneId
        LIMIT 1
    """)
    suspend fun getByScope(roleId: String, userId: String, sceneId: String): RoleLiveStateEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(state: RoleLiveStateEntity)

    /** 定向更新状态 JSON 与溯源两列 */
    @Query("""
        UPDATE role_live_state
        SET fields_json = :fieldsJson,
            batch_id = :batchId,
            source_history_id = :sourceHistoryId,
            updated_at = :updatedAt
        WHERE state_id = :stateId
    """)
    suspend fun updateFields(
        stateId: String,
        fieldsJson: String,
        batchId: String?,
        sourceHistoryId: String?,
        updatedAt: Long
    ): Int

    @Query("DELETE FROM role_live_state WHERE state_id = :stateId")
    suspend fun deleteById(stateId: String): Int

    @Query("DELETE FROM role_live_state WHERE role_id = :roleId AND user_id = :userId AND scene_id = :sceneId")
    suspend fun deleteByScope(roleId: String, userId: String, sceneId: String): Int

    /** 清空角色记忆时跨场景整体删除 */
    @Query("DELETE FROM role_live_state WHERE role_id = :roleId AND user_id = :userId")
    suspend fun deleteByRoleAndUser(roleId: String, userId: String): Int
}
