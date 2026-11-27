// data/local/dao/RoomCardDao.kt
package com.ai.stargglechat.data.local.dao

import androidx.room.*
import com.ai.stargglechat.data.local.entity.RoomCardEntity

@Dao
interface RoomCardDao {

    @Query("SELECT * FROM room_card WHERE room_id = :roomId")
    suspend fun getByRoomId(roomId: String): RoomCardEntity?

    @Query("SELECT * FROM room_card WHERE room_id = :roomId AND user_id = :userId")
    suspend fun getByUserAndRoomId(userId: String, roomId: String): RoomCardEntity?

    /**
     * 带过滤条件的列表查询
     */
    @Query("""
        SELECT * FROM room_card
        WHERE (:userId IS NULL OR user_id = :userId)
          AND (:roomId IS NULL OR room_id = :roomId)
          AND (:sceneType IS NULL OR scene_type = :sceneType)
          AND (:roomName IS NULL OR room_name LIKE '%' || :roomName || '%')
        LIMIT :limit OFFSET :offset
    """)
    suspend fun getAll(
        userId: String? = null,
        roomId: String? = null,
        sceneType: String? = null,
        roomName: String? = null,
        limit: Int = 100,
        offset: Int = 0
    ): List<RoomCardEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(room: RoomCardEntity)

    @Update
    suspend fun update(room: RoomCardEntity)

    @Query("DELETE FROM room_card WHERE room_id = :roomId")
    suspend fun deleteByRoomId(roomId: String): Int

    @Query("DELETE FROM room_card WHERE room_id = :roomId AND user_id = :userId")
    suspend fun deleteByUserAndRoom(userId: String, roomId: String): Int

    @Query("""
        SELECT * FROM room_card
        WHERE (:sceneType IS NULL OR scene_type = :sceneType)
          AND (:roomName IS NULL OR room_name LIKE '%' || :roomName || '%')
          AND (:tagFilter IS NULL OR tag_list LIKE '%' || :tagFilter || '%')
        LIMIT :limit OFFSET :offset
    """)
    suspend fun searchByTag(
        sceneType: String? = null,
        roomName: String? = null,
        tagFilter: String? = null,
        limit: Int = 100,
        offset: Int = 0
    ): List<RoomCardEntity>

    @Query("SELECT COUNT(*) FROM room_card WHERE (:userId IS NULL OR user_id = :userId) AND (:sceneType IS NULL OR scene_type = :sceneType)")
    suspend fun count(userId: String? = null, sceneType: String? = null): Int

    /**
     * 复杂查询：获取聊天室卡片列表（用于聊天列表）
     * 依赖表：user_dialogue_history, room_dialogue_history, room_members
     * 返回自定义数据类
     */
    data class ChatRoomCardItem(
        val roomId: String,
        val userId: String,
        val roomHeadImg: String?,
        val roomName: String,
        val lastChatTime: Long?,
        val memberCount: Int,
        val lastMessage: String?,
        val sceneId: String?
    )

    @Query("""
        SELECT
            r.room_id AS roomId,
            r.user_id AS userId,
            r.room_head_img AS roomHeadImg,
            r.room_name AS roomName,
            last_time.last_chat_time AS lastChatTime,
            COALESCE(member_cnt.cnt, 0) AS memberCount,
            last_msg.last_message AS lastMessage,
            last_time.scene_id AS sceneId
        FROM room_card r
        INNER JOIN (
            SELECT room_id, scene_id, MAX(dialogue_time) AS last_chat_time
            FROM room_dialogue_history
            WHERE user_id = :userId
            GROUP BY room_id, scene_id
        ) last_time ON r.room_id = last_time.room_id
        LEFT JOIN (
            SELECT room_id, scene_id, system_dialogue AS last_message
            FROM room_dialogue_history
            WHERE room_history_id IN (
                SELECT MAX(room_history_id)
                FROM room_dialogue_history
                WHERE user_id = :userId
                GROUP BY room_id, scene_id
            )
            AND user_id = :userId
        ) last_msg ON r.room_id = last_msg.room_id AND last_time.scene_id = last_msg.scene_id
        LEFT JOIN (
            SELECT room_id, COUNT(*) AS cnt
            FROM room_members
            GROUP BY room_id
        ) member_cnt ON r.room_id = member_cnt.room_id
        WHERE EXISTS (
            SELECT 1 FROM room_dialogue_history h
            WHERE h.room_id = r.room_id AND h.user_id = :userId
              AND h.scene_id = last_time.scene_id
        )
        ORDER BY last_time.last_chat_time DESC
    """)
    suspend fun getChatRoomCards(userId: String): List<ChatRoomCardItem>

    /**
     * 动态条件查询（对应 select_by_complex_conditions）
     */
    @Query("""
        SELECT * FROM room_card
        WHERE (:roomId IS NULL OR room_id = :roomId)
          AND (:userId IS NULL OR user_id = :userId)
          AND (:roomName IS NULL OR room_name LIKE '%' || :roomName || '%')
          AND (:sceneType IS NULL OR scene_type = :sceneType)
    """)
    suspend fun getByComplexConditions(
        roomId: String? = null,
        userId: String? = null,
        roomName: String? = null,
        sceneType: String? = null
    ): List<RoomCardEntity>
}