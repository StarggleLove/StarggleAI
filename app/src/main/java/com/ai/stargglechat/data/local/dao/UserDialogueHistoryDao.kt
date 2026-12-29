// data/local/dao/UserDialogueHistoryDao.kt
package com.ai.stargglechat.data.local.dao

import androidx.room.*
import com.ai.stargglechat.data.local.entity.EmbeddingRowRef
import com.ai.stargglechat.data.local.entity.UserDialogueHistoryEntity

@Dao
interface UserDialogueHistoryDao {

    @Query("SELECT * FROM user_dialogue_history WHERE history_id = :historyId")
    suspend fun getById(historyId: String): UserDialogueHistoryEntity?

    /** 获取最近的对话记录（降序查再反转，实现时间升序返回） */
    @Query("""
        SELECT * FROM user_dialogue_history
        WHERE role_id = :roleId
          AND user_id = :userId
          AND scene_id = :sceneId
          AND system_dialogue IS NOT NULL AND system_dialogue != ''
          AND (:isSuccess IS NULL OR is_success = :isSuccess)
          AND (:isRefined IS NULL OR is_refined = :isRefined)
        ORDER BY history_id DESC
        LIMIT :limit
    """)
    suspend fun getRecentDialogues(
        roleId: String,
        userId: String,
        sceneId: String,
        limit: Int = 10,
        isSuccess: String? = null,
        isRefined: String? = null
    ): List<UserDialogueHistoryEntity> // 调用方需手动反转列表

    /** 获取最近失败的对话记录 */
    @Query("""
        SELECT * FROM user_dialogue_history
        WHERE history_id = (
            SELECT MAX(history_id) FROM user_dialogue_history
            WHERE role_id = :roleId
              AND user_id = :userId
              AND scene_id = :sceneId
              AND is_success = '0'
        )
    """)
    suspend fun getRecentFailedDialogue(
        roleId: String,
        userId: String,
        sceneId: String
    ): UserDialogueHistoryEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(dialogue: UserDialogueHistoryEntity)

    @Update
    suspend fun update(dialogue: UserDialogueHistoryEntity)

    @Query("DELETE FROM user_dialogue_history WHERE history_id = :historyId")
    suspend fun deleteById(historyId: String): Int

    /** 按角色、用户、场景删除所有 */
    @Query("""
        DELETE FROM user_dialogue_history 
        WHERE role_id = :roleId
          AND user_id = :userId
          AND scene_id = :sceneId
    """)
    suspend fun deleteByRoleUserScene(roleId: String, userId: String, sceneId: String): Int

    /** 删除最新的一条记录 */
    @Query("""
        DELETE FROM user_dialogue_history
        WHERE history_id = (
            SELECT history_id FROM user_dialogue_history
            WHERE role_id = :roleId
              AND user_id = :userId
              AND scene_id = :sceneId
            ORDER BY history_id DESC
            LIMIT 1
        )
    """)
    suspend fun deleteMaxByRoleUserScene(roleId: String, userId: String, sceneId: String): Int

    /** 获取所有未精炼的总结记录 */
    @Query("""
        SELECT * FROM user_dialogue_history
        WHERE role_id = :roleId
          AND user_id = :userId
          AND scene_id = :sceneId
          AND refining_dialogue IS NOT NULL
          AND is_refined_summary = '0'
    """)
    suspend fun getAllUnrefinedSummary(roleId: String, userId: String, sceneId: String): List<UserDialogueHistoryEntity>

    /** 批量更新早于指定ID的记录为已精炼 */
    @Query("""
        UPDATE user_dialogue_history
        SET is_refined = '1'
        WHERE role_id = :roleId
          AND user_id = :userId
          AND scene_id = :sceneId
          AND is_refined = '0'
          AND history_id < :historyId
    """)
    suspend fun updateAllIsRefined(roleId: String, userId: String, sceneId: String, historyId: String): Int

    /** 将最近的5条记录 is_refined 重置为 0 */
    @Query("""
        UPDATE user_dialogue_history
        SET is_refined = '0'
        WHERE history_id IN (
            SELECT history_id FROM user_dialogue_history
            WHERE role_id = :roleId
              AND user_id = :userId
              AND scene_id = :sceneId
            ORDER BY history_id DESC
            LIMIT 5
        )
    """)
    suspend fun updateRecentFiveNotRefined(roleId: String, userId: String, sceneId: String): Int

    /** 将最近5条已精炼记录重置为 0 */
    @Query("""
        UPDATE user_dialogue_history
        SET is_refined = '0'
        WHERE history_id IN (
            SELECT history_id FROM user_dialogue_history
            WHERE role_id = :roleId
              AND user_id = :userId
              AND scene_id = :sceneId
                AND is_refined = '1'
            ORDER BY history_id DESC
            LIMIT 5
        )
    """)
    suspend fun updateRecentFiveRefinedToNot(roleId: String, userId: String, sceneId: String): Int

    /** 统计记录数 */
    @Query("""
        SELECT COUNT(*) FROM user_dialogue_history
        WHERE role_id = :roleId
          AND user_id = :userId
          AND scene_id = :sceneId
    """)
    suspend fun countByRoleUserScene(roleId: String, userId: String, sceneId: String): Int

    /** 分页查询历史（升序返回，用于前端加载更多） */
    @Query("""
        SELECT * FROM user_dialogue_history
        WHERE role_id = :roleId
          AND user_id = :userId
          AND scene_id = :sceneId
          AND is_success = '1'
          AND (:beforeId IS NULL OR history_id < :beforeId)
        ORDER BY history_id DESC
        LIMIT :limit
    """)
    suspend fun getHistoryByPage(
        roleId: String,
        userId: String,
        sceneId: String,
        limit: Int,
        beforeId: String? = null
    ): List<UserDialogueHistoryEntity> // 调用方需反转列表使其升序

    /**
     * 查询指定场景下所有已存储语义向量的对话记录（用于深度记忆检索）。
     * 返回结果按 history_id 升序（可随业务调整）。
     */
    @Query("""
        SELECT * FROM user_dialogue_history
        WHERE role_id = :roleId
          AND user_id = :userId
          AND scene_id = :sceneId
          AND embedding_vector IS NOT NULL
          AND embedding_vector != ''
        ORDER BY history_id ASC
    """)
    suspend fun getAllWithEmbeddingVector(
        roleId: String,
        userId: String,
        sceneId: String
    ): List<UserDialogueHistoryEntity>

    /** 向量重建批查询：按主键 keyset 游标分页，仅取已带向量的行（重建 = 原位覆写）。
     *  用 keyset 而非 OFFSET：重建失败的行被置空退出候选集时游标不偏移，不漏行。 */
    @Query("""
        SELECT * FROM user_dialogue_history
        WHERE history_id > :afterId
          AND embedding_vector IS NOT NULL AND embedding_vector != ''
        ORDER BY history_id ASC
        LIMIT :limit
    """)
    suspend fun getVectorBackfillBatch(limit: Int, afterId: String): List<UserDialogueHistoryEntity>

    /** 定点覆写单行向量；vectorStr 为 NULL 时清空（重建失败的行退出后续扫描与召回）。 */
    @Query("UPDATE user_dialogue_history SET embedding_vector = :vectorStr WHERE history_id = :historyId")
    suspend fun updateEmbeddingVector(historyId: String, vectorStr: String?)

    /**
     * 深度记忆召回投影：只取向量召回所需四列，按 history_id DESC 取最近 N 行
     * （雪花 TEXT 等宽字典序==数值序，与 getRecentDialogues 同口径），
     * 避免语料增长后 SELECT * 全实体载入。
     */
    @Query("""
        SELECT history_id, embedding_vector, user_dialogue, system_dialogue
        FROM user_dialogue_history
        WHERE role_id = :roleId
          AND user_id = :userId
          AND scene_id = :sceneId
          AND embedding_vector IS NOT NULL AND embedding_vector != ''
        ORDER BY history_id DESC
        LIMIT :limit
    """)
    suspend fun getEmbeddingRefs(
        roleId: String,
        userId: String,
        sceneId: String,
        limit: Int
    ): List<EmbeddingRowRef>

    /** 定向更新总结状态两列（总结任务的并发写与向量写回互不覆盖）。 */
    @Query("""
        UPDATE user_dialogue_history
        SET is_refined_summary = :isRefinedSummary, refining_dialogue = :refiningDialogue
        WHERE history_id = :historyId
    """)
    suspend fun updateSummaryState(historyId: String, isRefinedSummary: String, refiningDialogue: String?): Int

    /**
     * 仅当行仍处于「总结中」（is_refined_summary='2'）时复位为 '0' 并清占位。
     * 晚到/失败任务用它复位时，不会清掉更新一轮任务刚写入的总结中状态。
     */
    @Query("""
        UPDATE user_dialogue_history
        SET is_refined_summary = '0', refining_dialogue = NULL
        WHERE history_id = :historyId AND is_refined_summary = '2'
    """)
    suspend fun resetSummaryStateIfInProgress(historyId: String): Int

    /**
     * 定向更新回复状态五列（回复落库主路径）。
     * 变体两列非重回时原样写回（调用方从写前重读的实体取值），
     * 使 is_refined_summary / refining_dialogue / embedding_vector 等并发写不被整实体快照覆盖。
     */
    @Query("""
        UPDATE user_dialogue_history
        SET system_dialogue = :systemDialogue,
            is_success = :isSuccess,
            dialogue_time = :dialogueTime,
            system_dialogue_variants = :systemDialogueVariants,
            system_dialogue_variant_index = :systemDialogueVariantIndex
        WHERE history_id = :historyId
    """)
    suspend fun updateReplyState(
        historyId: String,
        systemDialogue: String,
        isSuccess: String,
        dialogueTime: Long,
        systemDialogueVariants: String?,
        systemDialogueVariantIndex: Int?
    ): Int
}