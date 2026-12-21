// data/local/dao/UserDialogueEventDao.kt
package com.ai.stargglechat.data.local.dao

import androidx.room.*
import com.ai.stargglechat.data.local.entity.UserDialogueEventEntity

@Dao
interface UserDialogueEventDao {

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAll(events: List<UserDialogueEventEntity>)

    /** 获取指定角色和用户的事件时间线（按创建时间升序，取最旧的 limit 条） */
    @Query("""
        SELECT * FROM user_dialogue_events
        WHERE role_id = :roleId AND user_id = :userId
        ORDER BY created_at ASC
        LIMIT :limit
    """)
    suspend fun getByRoleAndUser(
        roleId: String,
        userId: String,
        limit: Int = 20
    ): List<UserDialogueEventEntity>

    /** FIFO 淘汰：删除最旧的 N 条事件（保持总数不超过上限） */
    @Query("""
        DELETE FROM user_dialogue_events
        WHERE event_id IN (
            SELECT event_id FROM user_dialogue_events
            WHERE role_id = :roleId AND user_id = :userId
            ORDER BY created_at ASC
            LIMIT :count
        )
    """)
    suspend fun deleteOldest(roleId: String, userId: String, count: Int): Int

    /** 删除指定角色和用户的所有事件（清空记忆时用，跨场景整体清空） */
    @Query("DELETE FROM user_dialogue_events WHERE role_id = :roleId AND user_id = :userId")
    suspend fun deleteByRoleAndUser(roleId: String, userId: String): Int

    /** 删除指定场景的事件（删除单个会话场景时级联清理） */
    @Query("""
        DELETE FROM user_dialogue_events
        WHERE role_id = :roleId AND user_id = :userId AND scene_id = :sceneId
    """)
    suspend fun deleteByRoleUserScene(roleId: String, userId: String, sceneId: String): Int

    /** 按溯源对话记录删除事件（撤回整条消息时级联清理） */
    @Query("DELETE FROM user_dialogue_events WHERE source_history_id = :historyId")
    suspend fun deleteBySourceHistoryId(historyId: String): Int

    /** 获取当前事件总数 */
    @Query("""
        SELECT COUNT(*) FROM user_dialogue_events
        WHERE role_id = :roleId AND user_id = :userId
    """)
    suspend fun countByRoleAndUser(roleId: String, userId: String): Int
}
