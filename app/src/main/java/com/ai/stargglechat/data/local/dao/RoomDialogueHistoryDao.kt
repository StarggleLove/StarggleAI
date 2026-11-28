// data/local/dao/RoomDialogueHistoryDao.kt
package com.ai.stargglechat.data.local.dao

import androidx.room.*
import com.ai.stargglechat.data.local.entity.RoomDialogueHistoryEntity

@Dao
interface RoomDialogueHistoryDao {

    @Query("SELECT * FROM room_dialogue_history WHERE room_history_id = :roomHistoryId")
    suspend fun getById(roomHistoryId: Int): RoomDialogueHistoryEntity?

    /** 获取最近的对话记录（按时间升序返回） */
    @Query("""
        SELECT * FROM room_dialogue_history
        WHERE user_id = :userId
          AND (:roomId IS NULL OR room_id = :roomId)
          AND (:roleId IS NULL OR role_id = :roleId)
          AND (:chatNo IS NULL OR chat_no = :chatNo)
          AND (:onlySuccess = 0 OR is_success = '1')
        ORDER BY dialogue_time DESC
        LIMIT :limit
    """)
    suspend fun getRecentDialogues(
        userId: String,
        roomId: String? = null,
        roleId: String? = null,
        chatNo: String? = null,
        onlySuccess: Boolean = false,
        limit: Int = 50
    ): List<RoomDialogueHistoryEntity>  // 调用方需手动反转以获得升序

    /** 统计指定场景下的对话记录数 */
    @Query("SELECT COUNT(*) FROM room_dialogue_history WHERE room_id = :roomId AND user_id = :userId AND scene_id = :sceneId")
    suspend fun countByRoomUserScene(roomId: String, userId: String, sceneId: String): Int

    /** 统计按批次号分组计数 */
    @Query("""
        SELECT room_id, user_id, chat_no, COUNT(*) AS chatLine
        FROM room_dialogue_history
        WHERE user_id = :userId
          AND (:roomId IS NULL OR room_id = :roomId)
          AND (:roleId IS NULL OR role_id = :roleId)
          AND (:chatNo IS NULL OR chat_no = :chatNo)
          AND (:isRefined IS NULL OR is_sensitive = :isRefined)
        GROUP BY room_id, user_id, chat_no
    """)
    suspend fun getRecentDialoguesCount(
        userId: String,
        roomId: String? = null,
        roleId: String? = null,
        chatNo: String? = null,
        isRefined: Int? = null
    ): List<DialogueCountResult>

    data class DialogueCountResult(
        val room_id: String,
        val user_id: String,
        val chat_no: String,
        val chatLine: Int  // 注意：这里不需要反引号，因为别名 chatLine
    )

    /** 批量更新历史记录中的用户对话为 null（仅保留每个 chat_no 的第一条） */
    @Query("""
        UPDATE room_dialogue_history
        SET user_dialogue = NULL
        WHERE room_id = :roomId
          AND room_history_id NOT IN (
              SELECT MIN(room_history_id) FROM room_dialogue_history
              WHERE room_id = :roomId
              GROUP BY chat_no
          )
    """)
    suspend fun updateHisUserDialogue(roomId: String): Int

    @Query("DELETE FROM room_dialogue_history WHERE room_id = :roomId AND user_id = :userId")
    suspend fun deleteByRoomAndUser(roomId: String, userId: String): Int

    /** 删除指定场景下的对话历史记录 */
    @Query("DELETE FROM room_dialogue_history WHERE room_id = :roomId AND user_id = :userId AND scene_id = :sceneId")
    suspend fun deleteByRoomUserAndScene(roomId: String, userId: String, sceneId: String): Int

    /** 删除最新一条记录（按 dialogue_time） */
    @Query("DELETE FROM room_dialogue_history WHERE room_history_id = (SELECT room_history_id FROM room_dialogue_history WHERE room_id = :roomId AND user_id = :userId ORDER BY dialogue_time DESC LIMIT 1)")
    suspend fun deleteMaxByRoomAndUser(roomId: String, userId: String): Int

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(dialogue: RoomDialogueHistoryEntity): Long

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAll(dialogues: List<RoomDialogueHistoryEntity>)

    @Update
    suspend fun update(dialogue: RoomDialogueHistoryEntity)

    @Query("DELETE FROM room_dialogue_history WHERE room_history_id = :roomHistoryId")
    suspend fun deleteById(roomHistoryId: Int): Int

    /** 「重回」定位：获取指定记录之前（不含）最近一条带用户输入的记录
     *  （真实用户消息 userContentVisible=1 / 点名触发消息 userContentVisible=0，两者 user_dialogue 均非空） */
    @Query("""
        SELECT * FROM room_dialogue_history
        WHERE room_id = :roomId
          AND user_id = :userId
          AND room_history_id < :beforeId
          AND user_dialogue IS NOT NULL AND user_dialogue != ''
          AND (:sceneId IS NULL OR scene_id = :sceneId)
        ORDER BY room_history_id DESC
        LIMIT 1
    """)
    suspend fun getNearestUserInputBefore(
        roomId: String,
        userId: String,
        beforeId: Int,
        sceneId: String? = null
    ): RoomDialogueHistoryEntity?

    /** 按条件查询 */
    @Query("""
        SELECT * FROM room_dialogue_history
        WHERE (:roomId IS NULL OR room_id = :roomId)
          AND (:userId IS NULL OR user_id = :userId)
          AND (:roleId IS NULL OR role_id = :roleId)
          AND (:chatNo IS NULL OR chat_no = :chatNo)
          AND (:isSuccess IS NULL OR is_success = :isSuccess)
        ORDER BY dialogue_time DESC
        LIMIT :limit OFFSET :offset
    """)
    suspend fun getByConditions(
        roomId: String? = null,
        userId: String? = null,
        roleId: String? = null,
        chatNo: String? = null,
        isSuccess: String? = null,
        limit: Int = 100,
        offset: Int = 0
    ): List<RoomDialogueHistoryEntity>

    @Query("""
        SELECT COUNT(*) FROM room_dialogue_history
        WHERE (:roomId IS NULL OR room_id = :roomId)
          AND (:userId IS NULL OR user_id = :userId)
          AND (:roleId IS NULL OR role_id = :roleId)
          AND (:chatNo IS NULL OR chat_no = :chatNo)
          AND (:isSuccess IS NULL OR is_success = :isSuccess)
    """)
    suspend fun countByConditions(
        roomId: String? = null,
        userId: String? = null,
        roleId: String? = null,
        chatNo: String? = null,
        isSuccess: String? = null
    ): Int

    /** 分页获取历史（基于 room_history_id 游标，升序返回） */
    @Query("""
        SELECT * FROM room_dialogue_history
        WHERE room_id = :roomId AND user_id = :userId
          AND (:onlySuccess = 0 OR is_success = '1')
          AND (:sceneId IS NULL OR scene_id = :sceneId)
          AND (:beforeId IS NULL OR room_history_id < :beforeId)
          AND (:visibleOnly = 0 OR user_content_visible = 1)
        ORDER BY room_history_id DESC
        LIMIT :limit
    """)
    suspend fun getHistoryByPage(
        roomId: String,
        userId: String,
        onlySuccess: Boolean = false,
        sceneId: String? = null,
        beforeId: Int? = null,
        limit: Int = 10,
        visibleOnly: Boolean = false
    ): List<RoomDialogueHistoryEntity> // 调用方需反转

    /** 根据 chat_no 批量删除 */
    @Query("DELETE FROM room_dialogue_history WHERE room_id = :roomId AND user_id = :userId AND chat_no = :chatNo")
    suspend fun deleteByChatNo(roomId: String, userId: String, chatNo: String): Int

    /** 更新角色头像 */
    @Query("UPDATE room_dialogue_history SET role_head_img = :newHeadImg WHERE role_id = :roleId")
    suspend fun updateRoleHeadImgByRoleId(roleId: String, newHeadImg: String): Int

    /** 清空某个 room 下某个 user 的 user_dialogue 为 NULL（用于撤回/重置） */
    @Query("UPDATE room_dialogue_history SET user_dialogue = NULL WHERE room_history_id = :roomHistoryId")
    suspend fun clearUserDialogue(roomHistoryId: Int): Int

    @Query("UPDATE room_dialogue_history SET system_dialogue = '' WHERE room_history_id = :roomHistoryId")
    suspend fun clearSystemDialogue(roomHistoryId: Int): Int

    /**
     * 统计 room_id 下、user_id 的两个 room_history_id 之间（不含端点）的记录数
     * 用于判断撤回时与总结记录的距离
     */
    @Query("""
        SELECT COUNT(*) FROM room_dialogue_history
        WHERE room_id = :roomId AND user_id = :userId
          AND room_history_id > :startId
          AND room_history_id < :endId
    """)
    suspend fun countBetweenIds(
        roomId: String,
        userId: String,
        startId: Int,
        endId: Int
    ): Int

    /** 按 room_id 和 user_id 查询成功记录（可选升序，可选场景过滤，可选限制条数） */
    @Query("""
    SELECT * FROM room_dialogue_history
    WHERE room_id = :roomId AND user_id = :userId
      AND (:onlySuccess = 0 OR is_success = '1')
      AND (:sceneId IS NULL OR scene_id = :sceneId)
    ORDER BY room_history_id DESC
    LIMIT :limit
    """)
    suspend fun getDialoguesByRoomAndUser(
        roomId: String,
        userId: String,
        onlySuccess: Boolean = true,
        sceneId: String? = null,
        limit: Int = Int.MAX_VALUE
    ): List<RoomDialogueHistoryEntity>

    /** 按 room_id 和 user_id 统计成功记录数（用于总结阈值判断，避免全量加载） */
    @Query("""
    SELECT COUNT(*) FROM room_dialogue_history
    WHERE room_id = :roomId AND user_id = :userId
      AND (:onlySuccess = 0 OR is_success = '1')
      AND (:sceneId IS NULL OR scene_id = :sceneId)
    """)
    suspend fun countDialoguesByRoomAndUser(
        roomId: String,
        userId: String,
        onlySuccess: Boolean = true,
        sceneId: String? = null
    ): Int

    /** 获取指定 chat_no 批次下的所有 room_history_id，用于撤回时级联清理 RAG/NPC 记忆 */
    @Query("SELECT room_history_id FROM room_dialogue_history WHERE room_id = :roomId AND user_id = :userId AND chat_no = :chatNo")
    suspend fun getIdsByChatNo(roomId: String, userId: String, chatNo: String): List<Int>

    /** 获取指定场景下开场白记录的最小 room_history_id（userDialogue 为空的首条记录） */
    @Query("""
        SELECT MIN(room_history_id) FROM room_dialogue_history
        WHERE room_id = :roomId AND scene_id = :sceneId AND user_id = :userId
          AND (user_dialogue IS NULL OR user_dialogue = '')
    """)
    suspend fun getMinHistoryIdByRoomScene(roomId: String, sceneId: String, userId: String): Int?

    /** RAG语义检索：获取指定房间/场景下所有已存储向量的成功对话记录 */
    @Query("""
        SELECT * FROM room_dialogue_history
        WHERE room_id = :roomId AND user_id = :userId
          AND is_success = '1'
          AND (:sceneId IS NULL OR scene_id = :sceneId)
          AND embedding_vector IS NOT NULL
          AND embedding_vector != ''
        ORDER BY room_history_id DESC
        LIMIT :limit
    """)
    suspend fun getAllWithEmbeddingVector(
        roomId: String,
        userId: String,
        sceneId: String? = null,
        limit: Int = 200
    ): List<RoomDialogueHistoryEntity>

    /** 向量重建批查询：按主键 keyset 游标分页，仅取已带向量的行（重建 = 原位覆写）。
     *  用 keyset 而非 OFFSET：重建失败的行被置空退出候选集时游标不偏移，不漏行。 */
    @Query("""
        SELECT * FROM room_dialogue_history
        WHERE room_history_id > :afterId
          AND embedding_vector IS NOT NULL AND embedding_vector != ''
        ORDER BY room_history_id ASC
        LIMIT :limit
    """)
    suspend fun getVectorBackfillBatch(limit: Int, afterId: Int): List<RoomDialogueHistoryEntity>

    /** 定点覆写单行向量；vectorStr 为 NULL 时清空（重建失败的行退出后续扫描与召回）。 */
    @Query("UPDATE room_dialogue_history SET embedding_vector = :vectorStr WHERE room_history_id = :roomHistoryId")
    suspend fun updateEmbeddingVector(roomHistoryId: Int, vectorStr: String?)
}