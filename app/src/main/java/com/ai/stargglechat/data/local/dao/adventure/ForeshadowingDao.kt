// data/local/dao/adventure/ForeshadowingDao.kt
package com.ai.stargglechat.data.local.dao.adventure

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.ai.stargglechat.data.local.entity.adventure.ForeshadowingEntity

@Dao
interface ForeshadowingDao {

    /**
     * 查询场景下所有活跃伏笔，按紧迫度降序、埋设轮次升序排列。
     * 用于 turnContext 注入时获取待回收的伏笔列表。
     */
    @Query("""
        SELECT * FROM adventure_foreshadowing
        WHERE room_id = :roomId AND scene_id = :sceneId
          AND status = 'ACTIVE'
        ORDER BY urgency_level DESC, planted_round ASC
    """)
    suspend fun getActiveByRoomAndScene(roomId: String, sceneId: String): List<ForeshadowingEntity>

    /**
     * 按对话记录查询关联的伏笔（用于撤回时级联处理）。
     */
    @Query("SELECT * FROM adventure_foreshadowing WHERE room_history_id = :roomHistoryId")
    suspend fun getByHistoryId(roomHistoryId: Int): List<ForeshadowingEntity>

    /**
     * 按 roomHistoryId 删除（覆盖写入前清理旧数据，保证幂等）。
     */
    @Query("DELETE FROM adventure_foreshadowing WHERE room_history_id = :roomHistoryId")
    suspend fun deleteByHistoryId(roomHistoryId: Int): Int

    /**
     * 按房间+场景清理所有伏笔。
     */
    @Query("DELETE FROM adventure_foreshadowing WHERE room_id = :roomId AND scene_id = :sceneId")
    suspend fun deleteByRoomAndScene(roomId: String, sceneId: String): Int

    /**
     * 更新伏笔状态（回收/失效/升级时使用）。
     */
    @Query("""
        UPDATE adventure_foreshadowing
        SET status = :status,
            resolved_round = :resolvedRound,
            resolve_type = :resolveType,
            resolve_summary = :resolveSummary,
            updated_at = :now
        WHERE foreshadow_id = :foreshadowId
    """)
    suspend fun updateStatus(
        foreshadowId: String,
        status: String,
        resolvedRound: Long?,
        resolveType: String?,
        resolveSummary: String?,
        now: Long = System.currentTimeMillis()
    ): Int

    /**
     * 递增用户追问次数（检测到用户主动追问伏笔相关实体时触发）。
     */
    @Query("""
        UPDATE adventure_foreshadowing
        SET attention_count = attention_count + 1,
            updated_at = :now
        WHERE foreshadow_id = :id
    """)
    suspend fun incrementAttention(id: String, now: Long = System.currentTimeMillis()): Int

    /**
     * 伏笔升级关联：将旧伏笔标记为已升级，并指向新伏笔。
     */
    @Query("""
        UPDATE adventure_foreshadowing
        SET status = 'ESCALATED_TO',
            escalated_to_id = :escalatedToId,
            updated_at = :now
        WHERE foreshadow_id = :foreshadowId
    """)
    suspend fun updateEscalation(
        foreshadowId: String,
        escalatedToId: String,
        now: Long = System.currentTimeMillis()
    ): Int

    /**
     * 按实体名查询关联的活跃伏笔。
     * 用于 recall_memory 工具：查询实体时同时返回与该实体相关的伏笔。
     */
    @Query("""
        SELECT * FROM adventure_foreshadowing
        WHERE room_id = :roomId AND scene_id = :sceneId
          AND status = 'ACTIVE'
          AND related_entities LIKE '%' || :entityName || '%'
        ORDER BY urgency_level DESC
    """)
    suspend fun getActiveByEntityName(
        roomId: String, sceneId: String, entityName: String
    ): List<ForeshadowingEntity>

    /**
     * 更新最近被引用的轮次（叙事中提及伏笔关联实体时调用）。
     */
    @Query("""
        UPDATE adventure_foreshadowing
        SET last_referenced_round = :round, updated_at = :now
        WHERE foreshadow_id = :id
    """)
    suspend fun updateLastReferencedRound(id: String, round: Long, now: Long = System.currentTimeMillis()): Int

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(entity: ForeshadowingEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAll(entities: List<ForeshadowingEntity>)
}
