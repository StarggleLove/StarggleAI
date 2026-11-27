// data/local/dao/RoomDialogueHistorySummaryDao.kt
package com.ai.stargglechat.data.local.dao

import androidx.room.*
import com.ai.stargglechat.data.local.entity.RoomDialogueHistorySummaryEntity

@Dao
interface RoomDialogueHistorySummaryDao {

    @Query("SELECT * FROM room_dialogue_history_summary WHERE dialogue_summary_id = :id")
    suspend fun getById(id: String): RoomDialogueHistorySummaryEntity?

    /** 获取最近的总结记录（可选场景过滤） */
    @Query("""
        SELECT * FROM room_dialogue_history_summary
        WHERE room_id = :roomId AND user_id = :userId
          AND (:isRefined IS NULL OR is_refined = :isRefined)
          AND (:sceneId IS NULL OR scene_id = :sceneId)
        ORDER BY created_at DESC
        LIMIT :limit
    """)
    suspend fun getRecentSummaries(
        roomId: String,
        userId: String,
        isRefined: String? = null,
        sceneId: String? = null,
        limit: Int = 5
    ): List<RoomDialogueHistorySummaryEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(summary: RoomDialogueHistorySummaryEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAll(summaries: List<RoomDialogueHistorySummaryEntity>)

    @Update
    suspend fun update(summary: RoomDialogueHistorySummaryEntity)

    @Query("DELETE FROM room_dialogue_history_summary WHERE room_id = :roomId AND user_id = :userId")
    suspend fun deleteByRoomAndUser(roomId: String, userId: String): Int

    /** 通过 room_history_id 关联 room_dialogue_history，精准删除指定 scene 的总结 */
    @Query("""
        DELETE FROM room_dialogue_history_summary
        WHERE room_history_id IN (
            SELECT room_history_id FROM room_dialogue_history WHERE scene_id = :sceneId
        )
    """)
    suspend fun deleteBySceneId(sceneId: String): Int

    @Query("DELETE FROM room_dialogue_history_summary WHERE dialogue_summary_id = :id")
    suspend fun deleteById(id: String): Int

    /** 删除指定 room_history_id 的总结记录 */
    @Query("DELETE FROM room_dialogue_history_summary WHERE room_history_id = :roomHistoryId")
    suspend fun deleteByRoomHistoryId(roomHistoryId: String): Int

    /** 批量标记为已精炼 */
    @Query("UPDATE room_dialogue_history_summary SET is_refined = '1' WHERE dialogue_summary_id IN (:ids)")
    suspend fun markAsRefined(ids: List<String>): Int

    /** 获取最新一条总结记录（可选场景过滤） */
    @Query("""
        SELECT * FROM room_dialogue_history_summary
        WHERE room_id = :roomId AND user_id = :userId
          AND (:sceneId IS NULL OR scene_id = :sceneId)
        ORDER BY dialogue_summary_id DESC
        LIMIT 1
    """)
    suspend fun getLatestByRoomAndUser(
        roomId: String,
        userId: String,
        sceneId: String? = null
    ): RoomDialogueHistorySummaryEntity?

    /** 通过 scene_id 列直接删除（不依赖 room_dialogue_history 子查询） */
    @Query("DELETE FROM room_dialogue_history_summary WHERE scene_id = :sceneId")
    suspend fun deleteBySceneIdColumn(sceneId: String): Int
}