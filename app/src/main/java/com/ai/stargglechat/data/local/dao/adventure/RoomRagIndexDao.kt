package com.ai.stargglechat.data.local.dao.adventure

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.ai.stargglechat.data.local.entity.adventure.RoomRagIndexEntity

@Dao
interface RoomRagIndexDao {

    @Query("SELECT * FROM room_rag_index WHERE chunk_id = :chunkId")
    suspend fun getById(chunkId: String): RoomRagIndexEntity?

    /**
     * 加载指定房间+场景下所有已索引的 RAG 片段（用于全量语义检索）。
     * 限制最多 500 条，按 chat_no 降序。
     */
    @Query("""
        SELECT * FROM room_rag_index
        WHERE room_id = :roomId AND scene_id = :sceneId AND embedding_vector IS NOT NULL AND embedding_vector != ''
        ORDER BY chat_no DESC
        LIMIT 500
    """)
    suspend fun getAllByRoomAndScene(roomId: String, sceneId: String): List<RoomRagIndexEntity>

    /**
     * 按时间降序加载最近的 RAG 索引片段（用于无关键词过滤时的候选集截断）。
     * 用 dialogue_time 排序确保取到的是剧情时间线上最近的内容。
     */
    @Query("""
        SELECT * FROM room_rag_index
        WHERE room_id = :roomId AND scene_id = :sceneId AND embedding_vector IS NOT NULL AND embedding_vector != ''
        ORDER BY dialogue_time DESC
        LIMIT :limit
    """)
    suspend fun getRecentByRoomAndScene(roomId: String, sceneId: String, limit: Int = 100): List<RoomRagIndexEntity>

    /**
     * 关键词预筛：根据 NPC 名称和物品标签快速缩小候选集。
     * 多个条件使用 OR 拼接，每个条件在对应的标签列上做 LIKE 模糊匹配。
     * limit 参数控制候选集大小（建议 50-100）。
     */
    @Query("""
        SELECT * FROM room_rag_index
        WHERE room_id = :roomId AND scene_id = :sceneId
          AND embedding_vector IS NOT NULL AND embedding_vector != ''
          AND (
            npc_names LIKE '%' || :npcFilter || '%'
            OR item_tags LIKE '%' || :itemFilter || '%'
            OR location_tags LIKE '%' || :locationFilter || '%'
            OR keywords LIKE '%' || :keywordFilter || '%'
          )
        ORDER BY chat_no DESC
        LIMIT :limit
    """)
    suspend fun getByKeywordPreFilter(
        roomId: String,
        sceneId: String,
        npcFilter: String,
        itemFilter: String,
        locationFilter: String,
        keywordFilter: String,
        limit: Int = 80
    ): List<RoomRagIndexEntity>

    /**
     * 按 roomHistoryId 批量删除（新一轮覆盖写入前清理旧数据）。
     */
    @Query("DELETE FROM room_rag_index WHERE room_history_id = :roomHistoryId")
    suspend fun deleteByHistoryId(roomHistoryId: Int): Int

    /**
     * 按房间+场景清理所有 RAG 索引。
     */
    @Query("DELETE FROM room_rag_index WHERE room_id = :roomId AND scene_id = :sceneId")
    suspend fun deleteByRoomAndScene(roomId: String, sceneId: String): Int

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(entity: RoomRagIndexEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAll(entities: List<RoomRagIndexEntity>)

    /** 向量重建批查询：按主键 keyset 游标分页，仅取已带向量的行（重建 = 原位覆写）。
     *  用 keyset 而非 OFFSET：重建失败的行被置空退出候选集时游标不偏移，不漏行。 */
    @Query("""
        SELECT * FROM room_rag_index
        WHERE chunk_id > :afterId
          AND embedding_vector IS NOT NULL AND embedding_vector != ''
        ORDER BY chunk_id ASC
        LIMIT :limit
    """)
    suspend fun getVectorBackfillBatch(limit: Int, afterId: String): List<RoomRagIndexEntity>

    /** 定点覆写单行向量；vectorStr 为 NULL 时清空（重建失败的行退出后续扫描与召回）。 */
    @Query("UPDATE room_rag_index SET embedding_vector = :vectorStr WHERE chunk_id = :chunkId")
    suspend fun updateEmbeddingVector(chunkId: String, vectorStr: String?)
}
