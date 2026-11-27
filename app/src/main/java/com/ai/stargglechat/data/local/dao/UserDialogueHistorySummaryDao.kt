// data/local/dao/UserDialogueHistorySummaryDao.kt
package com.ai.stargglechat.data.local.dao

import androidx.room.*
import com.ai.stargglechat.data.local.entity.UserDialogueHistorySummaryEntity

@Dao
interface UserDialogueHistorySummaryDao {

    @Query("SELECT * FROM user_dialogue_history_summary WHERE user_summary_id = :id")
    suspend fun getById(id: String): UserDialogueHistorySummaryEntity?

    @Query("SELECT * FROM user_dialogue_history_summary WHERE history_id = :historyId")
    suspend fun getByHistoryId(historyId: String): UserDialogueHistorySummaryEntity?

    /** 根据角色、用户、场景获取总结（关联 user_dialogue_history） */
    @Query("""
        SELECT s.* FROM user_dialogue_history_summary s
        INNER JOIN user_dialogue_history u ON s.history_id = u.history_id
        WHERE s.role_id = :roleId AND s.user_id = :userId AND u.scene_id = :sceneId
        ORDER BY s.created_at DESC
    """)
    suspend fun getByRoleAndUser(
        roleId: String,
        userId: String,
        sceneId: String
    ): List<UserDialogueHistorySummaryEntity>

    @Query("""
        SELECT s.* FROM user_dialogue_history_summary s
        INNER JOIN user_dialogue_history u ON s.history_id = u.history_id
        WHERE s.role_id = :roleId AND s.user_id = :userId 
              AND u.scene_id = :sceneId AND s.summary_type = :summaryType
        ORDER BY s.created_at DESC
    """)
    suspend fun getByRoleUserAndType(
        roleId: String,
        userId: String,
        sceneId: String,
        summaryType: String
    ): List<UserDialogueHistorySummaryEntity>

    @Query("SELECT * FROM user_dialogue_history_summary ORDER BY user_summary_id LIMIT :limit OFFSET :offset")
    suspend fun getAll(limit: Int = 100, offset: Int = 0): List<UserDialogueHistorySummaryEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(summary: UserDialogueHistorySummaryEntity)

    @Update
    suspend fun update(summary: UserDialogueHistorySummaryEntity)

    @Query("DELETE FROM user_dialogue_history_summary WHERE user_summary_id = :id")
    suspend fun deleteById(id: String): Int

    /** 根据角色、用户、场景删除（通过关联表） */
    @Query("""
        DELETE FROM user_dialogue_history_summary
        WHERE history_id IN (
            SELECT history_id FROM user_dialogue_history
            WHERE role_id = :roleId AND user_id = :userId AND scene_id = :sceneId
        )
    """)
    suspend fun deleteByRoleIdAndUserId(roleId: String, userId: String, sceneId: String): Int

    /** 删除最新的总结记录（按最大 history_id，关联 scene_id） */
    @Query("""
        DELETE FROM user_dialogue_history_summary
        WHERE history_id = (
            SELECT MAX(u.history_id) 
            FROM user_dialogue_history u
            WHERE u.role_id = :roleId AND u.user_id = :userId AND u.scene_id = :sceneId
        )
        AND role_id = :roleId AND user_id = :userId
    """)
    suspend fun deleteMaxInfoByRoleIdAndUserId(roleId: String, userId: String, sceneId: String): Int

    /** 获取最新的总结记录（可选 type） */
    @Query("""
        SELECT s.* FROM user_dialogue_history_summary s
        INNER JOIN user_dialogue_history u ON s.history_id = u.history_id
        WHERE s.role_id = :roleId AND s.user_id = :userId AND u.scene_id = :sceneId
          AND (:summaryType IS NULL OR s.summary_type = :summaryType)
        ORDER BY s.created_at DESC
        LIMIT 1
    """)
    suspend fun getLatestByRoleAndUser(
        roleId: String,
        userId: String,
        sceneId: String,
        summaryType: String? = null
    ): UserDialogueHistorySummaryEntity?

    @Query("""
        SELECT COUNT(*) FROM user_dialogue_history_summary s
        INNER JOIN user_dialogue_history u ON s.history_id = u.history_id
        WHERE s.role_id = :roleId AND s.user_id = :userId AND u.scene_id = :sceneId
    """)
    suspend fun countByRoleAndUser(roleId: String, userId: String, sceneId: String): Int

    @Query("SELECT * FROM user_dialogue_history_summary WHERE summary_type = :summaryType")
    suspend fun getBySummaryType(summaryType: String): List<UserDialogueHistorySummaryEntity>

    /** 关键词模糊搜索（用于深层记忆） */
    @Query("""
        SELECT * FROM user_dialogue_history_summary
        WHERE user_refining_dialogue LIKE '%' || :keyword || '%'
        ORDER BY created_at DESC
    """)
    suspend fun getByKeyword(keyword: String): List<UserDialogueHistorySummaryEntity>

    // 由于 Room 不支持动态 OR 子句列表，多关键词搜索由 Repository 合并结果

    @Query("DELETE FROM user_dialogue_history_summary WHERE history_id = :historyId")
    suspend fun deleteByHistoryId(historyId: String): Int
}