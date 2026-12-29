// data/local/dao/UserDialogueEventDao.kt
package com.ai.stargglechat.data.local.dao

import androidx.room.*
import com.ai.stargglechat.data.local.entity.UserDialogueEventEntity

@Dao
interface UserDialogueEventDao {

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAll(events: List<UserDialogueEventEntity>)

    /** 获取指定角色和用户的有效事件时间线（ACTIVE，按创建时间升序，取最旧的 limit 条） */
    @Query("""
        SELECT * FROM user_dialogue_events
        WHERE role_id = :roleId AND user_id = :userId AND status = 'ACTIVE'
        ORDER BY created_at ASC
        LIMIT :limit
    """)
    suspend fun getByRoleAndUser(
        roleId: String,
        userId: String,
        limit: Int = 20
    ): List<UserDialogueEventEntity>

    /** 按溯源对话记录取事件（含 SUPERSEDED 墓碑，撤回软失效前读取用） */
    @Query("SELECT * FROM user_dialogue_events WHERE source_history_id = :historyId ORDER BY created_at ASC, event_id ASC")
    suspend fun getBySourceHistoryId(historyId: String): List<UserDialogueEventEntity>

    /** FIFO 淘汰：删除最旧的 N 条有效事件（墓碑不参与淘汰，避免挤掉有效记忆） */
    @Query("""
        DELETE FROM user_dialogue_events
        WHERE event_id IN (
            SELECT event_id FROM user_dialogue_events
            WHERE role_id = :roleId AND user_id = :userId AND status = 'ACTIVE'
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

    /** 按溯源对话记录物理删除事件（存量清理/测试用；撤回改走软失效） */
    @Query("DELETE FROM user_dialogue_events WHERE source_history_id = :historyId")
    suspend fun deleteBySourceHistoryId(historyId: String): Int

    /** 撤回软失效：将该来源事件中仍有效的行置为 SUPERSEDED（保留墓碑可审计） */
    @Query("""
        UPDATE user_dialogue_events SET status = 'SUPERSEDED'
        WHERE source_history_id = :historyId AND status = 'ACTIVE'
    """)
    suspend fun supersedeBySourceHistoryId(historyId: String): Int

    /**
     * 变体切换同步：来源行本次生效变体（或存量无变体归属）的事件恢复 ACTIVE，
     * 其余变体的事件置 SUPERSEDED——切回旧变体可恢复其事件。
     */
    @Query("""
        UPDATE user_dialogue_events
        SET status = CASE
            WHEN variant_index = :newIndex OR variant_index IS NULL THEN 'ACTIVE'
            ELSE 'SUPERSEDED'
        END
        WHERE source_history_id = :historyId
    """)
    suspend fun syncActiveVariant(historyId: String, newIndex: Int): Int

    /** 获取当前有效事件总数（FIFO 用，只数 ACTIVE） */
    @Query("""
        SELECT COUNT(*) FROM user_dialogue_events
        WHERE role_id = :roleId AND user_id = :userId AND status = 'ACTIVE'
    """)
    suspend fun countByRoleAndUser(roleId: String, userId: String): Int
}
