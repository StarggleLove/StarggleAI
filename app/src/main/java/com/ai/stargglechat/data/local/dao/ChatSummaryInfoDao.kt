// data/local/dao/ChatSummaryInfoDao.kt
package com.ai.stargglechat.data.local.dao

import androidx.room.*
import com.ai.stargglechat.data.local.entity.ChatSummaryInfoEntity

@Dao
interface ChatSummaryInfoDao {

    @Query("SELECT * FROM chat_summary_info WHERE chat_summary_id = :chatSummaryId")
    suspend fun getById(chatSummaryId: String): ChatSummaryInfoEntity?

    @Query("SELECT * FROM chat_summary_info WHERE history_id = :historyId")
    suspend fun getByHistoryId(historyId: String): ChatSummaryInfoEntity?

    /** 根据角色和用户获取总结列表（关联 user_dialogue_history） */
    @Query("""
        SELECT c.* FROM chat_summary_info c
        INNER JOIN user_dialogue_history u ON c.history_id = u.history_id
        WHERE u.role_id = :roleId AND u.user_id = :userId
    """)
    suspend fun getByRoleAndUser(roleId: String, userId: String): List<ChatSummaryInfoEntity>

    /** 获取最新的聊天总结标志（取最大 chat_summary_id） */
    @Query("""
        SELECT c.* FROM chat_summary_info c
        WHERE c.chat_summary_id = (
            SELECT MAX(c2.chat_summary_id)
            FROM chat_summary_info c2
            INNER JOIN user_dialogue_history u ON c2.history_id = u.history_id
            WHERE u.role_id = :roleId AND u.user_id = :userId
                AND u.scene_id = :sceneId
        )
    """)
    suspend fun getChatSummaryFlag(roleId: String, userId: String, sceneId: String): ChatSummaryInfoEntity?

    @Query("SELECT * FROM chat_summary_info ORDER BY chat_summary_id LIMIT :limit OFFSET :offset")
    suspend fun getAll(limit: Int = 100, offset: Int = 0): List<ChatSummaryInfoEntity>

    @Query("SELECT * FROM chat_summary_info WHERE refined_flag = :refinedFlag")
    suspend fun getByRefinedFlag(refinedFlag: String): List<ChatSummaryInfoEntity>

    @Query("SELECT * FROM chat_summary_info WHERE refined_flag = '0'")
    suspend fun getPendingSummaries(): List<ChatSummaryInfoEntity>

    @Query("SELECT * FROM chat_summary_info WHERE refined_flag = '2'")
    suspend fun getInProgressSummaries(): List<ChatSummaryInfoEntity>

    @Query("SELECT * FROM chat_summary_info WHERE refined_flag = '1'")
    suspend fun getCompletedSummaries(): List<ChatSummaryInfoEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(summary: ChatSummaryInfoEntity)

    @Update
    suspend fun update(summary: ChatSummaryInfoEntity)

    /** 定向更新精炼结果三列（总结任务并发写回，替换 get→copy→update 的整实体覆盖） */
    @Query("""
        UPDATE chat_summary_info
        SET refined_flag = :refinedFlag,
            refining_dialogue = :refiningDialogue,
            updated_at = :updatedAt
        WHERE chat_summary_id = :chatSummaryId
    """)
    suspend fun updateRefineResult(
        chatSummaryId: String,
        refinedFlag: String,
        refiningDialogue: String?,
        updatedAt: Long
    ): Int

    /**
     * 条件定向更新：仅当当前 refined_flag == :expectedFlag 时才写入新标志。
     * 晚到/失败任务的状态回退用它，避免覆盖已被其他任务推进的状态。
     * @return 命中的行数（0 = 行不存在或状态已被别的任务改变）
     */
    @Query("""
        UPDATE chat_summary_info
        SET refined_flag = :newFlag,
            refining_dialogue = :refiningDialogue,
            updated_at = :updatedAt
        WHERE chat_summary_id = :chatSummaryId AND refined_flag = :expectedFlag
    """)
    suspend fun updateRefineResultIfCurrent(
        chatSummaryId: String,
        expectedFlag: String,
        newFlag: String,
        refiningDialogue: String?,
        updatedAt: Long
    ): Int

    @Query("DELETE FROM chat_summary_info WHERE chat_summary_id = :chatSummaryId")
    suspend fun deleteById(chatSummaryId: String): Int

    /** 根据角色、用户、场景删除总结（关联 user_dialogue_history） */
    @Query("""
        DELETE FROM chat_summary_info
        WHERE history_id IN (
            SELECT history_id FROM user_dialogue_history
            WHERE role_id = :roleId AND user_id = :userId AND scene_id = :sceneId
        )
    """)
    suspend fun deleteByRoleUserScene(roleId: String, userId: String, sceneId: String): Int

    @Query("DELETE FROM chat_summary_info WHERE history_id = :historyId")
    suspend fun deleteByHistoryId(historyId: String): Int

    @Query("""
        SELECT COUNT(*) FROM chat_summary_info
        WHERE history_id IN (
            SELECT history_id FROM user_dialogue_history
            WHERE role_id = :roleId AND user_id = :userId
        )
    """)
    suspend fun countByRoleAndUser(roleId: String, userId: String): Int
}