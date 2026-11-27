// data/local/dao/RoleCardDao.kt
package com.ai.stargglechat.data.local.dao

import androidx.room.*
import androidx.sqlite.db.SupportSQLiteQuery
import com.ai.stargglechat.data.local.entity.RoleCardEntity

@Dao
interface RoleCardDao {

    @Query("SELECT * FROM role_card WHERE role_id = :roleId")
    suspend fun getByRoleId(roleId: String): RoleCardEntity?

    /** 通过 room_members 表关联查 room 成员的 role_card（用于 fillEmptyRoleDescs 回退匹配） */
    @Query("""
        SELECT * FROM role_card
        WHERE role_name = :roleName
          AND EXISTS(SELECT 1 FROM room_members WHERE role_id = role_card.role_id AND room_id = :roomId)
        LIMIT 1
    """)
    suspend fun getByRoomMember(roleName: String, roomId: String): RoleCardEntity?

    // ========== 列表查询（支持筛选与排序） ==========
    @Query("""
        SELECT * FROM role_card
        WHERE (:userId IS NULL OR user_id = :userId)
          AND (:sceneType IS NULL OR scene_type = :sceneType)
        ORDER BY updated_at DESC
        LIMIT :limit OFFSET :offset
    """)
    suspend fun getAllWithFilters(
        userId: String? = null,
        sceneType: String? = null,
        limit: Int = 100,
        offset: Int = 0
    ): List<RoleCardEntity>

    // 支持自定义排序字段（动态 SQL 困难，此处仅提供按 updated_at 的升降序，通过参数控制）
    @Query("""
        SELECT * FROM role_card
        WHERE (:userId IS NULL OR user_id = :userId)
          AND (:sceneType IS NULL OR scene_type = :sceneType)
        ORDER BY 
            CASE WHEN :orderDesc = 1 THEN updated_at END DESC,
            CASE WHEN :orderDesc = 0 THEN updated_at END ASC
        LIMIT :limit OFFSET :offset
    """)
    suspend fun getAllOrdered(
        userId: String? = null,
        sceneType: String? = null,
        orderDesc: Boolean = true,
        limit: Int = 100,
        offset: Int = 0
    ): List<RoleCardEntity>

    // ========== 搜索 ==========
    @Query("""
        SELECT * FROM role_card
        WHERE (:roleName IS NULL OR role_name LIKE '%' || :roleName || '%')
          AND (:sceneType IS NULL OR scene_type LIKE '%' || :sceneType || '%')
        ORDER BY updated_at DESC
        LIMIT :limit OFFSET :offset
    """)
    suspend fun search(
        roleName: String? = null,
        sceneType: String? = null,
        limit: Int = 100,
        offset: Int = 0
    ): List<RoleCardEntity>

    // ========== 带性别和关键词的高级搜索（原单关键词静态方法，保留兼容） ==========
    @Query("""
        SELECT * FROM role_card
        WHERE (:userId IS NULL OR user_id = :userId)
          AND (:sceneType IS NULL OR scene_type = :sceneType)
          AND (:roleName IS NULL OR role_name LIKE '%' || :roleName || '%')
          AND (
              (:sex1 IS NULL AND :sex2 IS NULL)
              OR (:sex1 IS NOT NULL AND role_sex LIKE '%' || :sex1 || '%')
              OR (:sex2 IS NOT NULL AND role_sex LIKE '%' || :sex2 || '%')
          )
          AND (:keyword IS NULL OR custom_content LIKE '%' || :keyword || '%')
        ORDER BY updated_at DESC
        LIMIT :limit OFFSET :offset
    """)
    suspend fun advancedSearch(
        userId: String? = null,
        sceneType: String? = null,
        roleName: String? = null,
        sex1: String? = null,
        sex2: String? = null,
        keyword: String? = null,
        limit: Int = 100,
        offset: Int = 0
    ): List<RoleCardEntity>

    /**
     * 原始查询方法，支持动态构建多关键词模糊搜索 SQL
     * 用于处理多个 content_keywords 时的 OR 条件
     */
    @RawQuery
    suspend fun advancedSearchRaw(query: SupportSQLiteQuery): List<RoleCardEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(role: RoleCardEntity)

    @Update
    suspend fun update(role: RoleCardEntity)

    @Query("DELETE FROM role_card WHERE role_id = :roleId")
    suspend fun deleteByRoleId(roleId: String): Int

    @Query("SELECT COUNT(*) FROM role_card WHERE (:userId IS NULL OR user_id = :userId)")
    suspend fun count(userId: String? = null): Int

    // ========== 复杂连接：获取用户的聊天角色卡列表（select_all_chat_role_card）==========
    // 返回包含角色信息和聊天统计的自定义数据类
    data class RoleCardChatItem(
        val roleId: String,
        val userId: String,
        val roleName: String,
        val roleSex: String,
        val roleAge: String,
        val roleHeadImg: String,
        val customContent: String?,
        val dialogueScene: String?,
        val sceneId: String?,
        val lastChatTime: String?,
        val chatCount: Int,
        val lastMessage: String?
    )

    /**
     * 修复：移除窗口函数 ROW_NUMBER()，改用关联子查询获取最新一条消息。
     * 仍保持原有的 LEFT JOIN 结构，将 latest 子查询改为基于 MAX(dialogue_time) 和 MAX(history_id) 的去重逻辑。
     */
    @Query("""
        SELECT 
            r.role_id AS roleId,
            r.user_id AS userId,
            r.role_name AS roleName,
            r.role_sex AS roleSex,
            r.role_age AS roleAge,
            r.role_head_img AS roleHeadImg,
            r.custom_content AS customContent,
            IFNULL(s.dialogue_scene, '默认场景') AS dialogueScene,
            IFNULL(s.scene_id, cnt.scene_id) AS sceneId,
            cnt.last_chat_time AS lastChatTime,
            cnt.chat_count AS chatCount,
            IFNULL(latest.msg, '') AS lastMessage
        FROM role_card r
        INNER JOIN (
            SELECT role_id, scene_id, COUNT(*) AS chat_count, MAX(dialogue_time) AS last_chat_time
            FROM user_dialogue_history
            WHERE user_id = :userId
            GROUP BY role_id, scene_id
        ) cnt ON r.role_id = cnt.role_id
        LEFT JOIN (
            SELECT 
                u1.role_id,
                u1.scene_id,
                CASE WHEN length(u1.system_dialogue) > 0 THEN u1.system_dialogue ELSE u1.user_dialogue END AS msg
            FROM user_dialogue_history u1
            WHERE u1.user_id = :userId
              AND (u1.system_dialogue IS NOT NULL OR u1.user_dialogue IS NOT NULL)
              AND u1.dialogue_time = (
                  SELECT MAX(u2.dialogue_time)
                  FROM user_dialogue_history u2
                  WHERE u2.user_id = :userId
                    AND u2.role_id = u1.role_id
                    AND u2.scene_id = u1.scene_id
              )
              AND u1.history_id = (
                  SELECT MAX(u3.history_id)
                  FROM user_dialogue_history u3
                  WHERE u3.user_id = :userId
                    AND u3.role_id = u1.role_id
                    AND u3.scene_id = u1.scene_id
                    AND u3.dialogue_time = u1.dialogue_time
              )
        ) latest ON r.role_id = latest.role_id AND cnt.scene_id = latest.scene_id
        LEFT JOIN role_card_scene s ON s.scene_id = cnt.scene_id
        ORDER BY cnt.last_chat_time DESC
        LIMIT :limit OFFSET :offset
    """)
    suspend fun getRoleChatList(
        userId: String,
        limit: Int = 100,
        offset: Int = 0
    ): List<RoleCardChatItem>
}