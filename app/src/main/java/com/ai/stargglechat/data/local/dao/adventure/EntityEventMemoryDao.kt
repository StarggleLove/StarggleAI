// data/local/dao/adventure/EntityEventMemoryDao.kt
package com.ai.stargglechat.data.local.dao.adventure

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.ai.stargglechat.data.local.entity.adventure.EntityEventMemoryEntity

@Dao
interface EntityEventMemoryDao {

    /**
     * 按实体名获取最近事件（核心查询）。
     * 用于 [recall_memory] 工具：LLM 按需查询指定实体的所有历史事件。
     */
    @Query("""
        SELECT * FROM entity_event_memory
        WHERE room_id = :roomId AND scene_id = :sceneId
          AND entity_name = :entityName
        ORDER BY dialogue_round DESC
        LIMIT :limit
    """)
    suspend fun getByEntity(
        roomId: String, sceneId: String, entityName: String, limit: Int = 20
    ): List<EntityEventMemoryEntity>

    /**
     * 批量按实体名获取事件。
     * 当 LLM 一次查询多个实体时（如"瘦子,随从"），合并为单次 SQL 查询。
     */
    @Query("""
        SELECT * FROM entity_event_memory
        WHERE room_id = :roomId AND scene_id = :sceneId
          AND entity_name IN (:entityNames)
        ORDER BY dialogue_round DESC
        LIMIT :limit
    """)
    suspend fun getByEntities(
        roomId: String, sceneId: String, entityNames: List<String>, limit: Int = 40
    ): List<EntityEventMemoryEntity>

    /**
     * 按 roomHistoryId 删除（覆盖写入前清理旧数据，保证幂等）。
     */
    @Query("DELETE FROM entity_event_memory WHERE room_history_id = :roomHistoryId")
    suspend fun deleteByHistoryId(roomHistoryId: Int): Int

    /**
     * 按房间+场景清理所有实体事件记忆。
     */
    @Query("DELETE FROM entity_event_memory WHERE room_id = :roomId AND scene_id = :sceneId")
    suspend fun deleteByRoomAndScene(roomId: String, sceneId: String): Int

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(entity: EntityEventMemoryEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAll(entities: List<EntityEventMemoryEntity>)
}
