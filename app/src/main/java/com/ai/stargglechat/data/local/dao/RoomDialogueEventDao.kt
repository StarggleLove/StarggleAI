// data/local/dao/RoomDialogueEventDao.kt
package com.ai.stargglechat.data.local.dao

import androidx.room.*
import com.ai.stargglechat.data.local.entity.RoomDialogueEventEntity

@Dao
interface RoomDialogueEventDao {

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(event: RoomDialogueEventEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAll(events: List<RoomDialogueEventEntity>)

    /** 获取指定房间和用户的事件时间线（按创建时间升序） */
    @Query("""
        SELECT * FROM room_dialogue_events
        WHERE room_id = :roomId AND user_id = :userId
        ORDER BY created_at ASC
        LIMIT :limit
    """)
    suspend fun getByRoomAndUser(
        roomId: String,
        userId: String,
        limit: Int = 20
    ): List<RoomDialogueEventEntity>

    /** FIFO 淘汰：删除最旧的 N 条事件（保持总数不超过上限） */
    @Query("""
        DELETE FROM room_dialogue_events
        WHERE event_id IN (
            SELECT event_id FROM room_dialogue_events
            WHERE room_id = :roomId AND user_id = :userId
            ORDER BY created_at ASC
            LIMIT :count
        )
    """)
    suspend fun deleteOldest(roomId: String, userId: String, count: Int): Int

    /** 删除指定房间和用户的所有事件 */
    @Query("DELETE FROM room_dialogue_events WHERE room_id = :roomId AND user_id = :userId")
    suspend fun deleteByRoomAndUser(roomId: String, userId: String): Int

    /** 获取当前事件总数 */
    @Query("""
        SELECT COUNT(*) FROM room_dialogue_events
        WHERE room_id = :roomId AND user_id = :userId
    """)
    suspend fun countByRoomAndUser(roomId: String, userId: String): Int
}
