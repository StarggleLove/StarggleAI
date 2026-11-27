// data/local/entity/RoleCardSceneEntity.kt
package com.ai.stargglechat.data.local.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
/**
 * 角色场景卡片表 （单人1v1聊天模式）
 */
@Entity(
    tableName = "role_card_scene",
    indices = [
        Index(value = ["user_id"]),
        Index(value = ["role_id"])
    ]
)
data class RoleCardSceneEntity(
    @PrimaryKey
    @ColumnInfo(name = "scene_id")
    val sceneId: String,

    @ColumnInfo(name = "user_id")
    val userId: String,

    @ColumnInfo(name = "role_id")
    val roleId: String,

    @ColumnInfo(name = "dialogue_scene")
    val dialogueScene: String? = null,

    @ColumnInfo(name = "opening_line")
    val openingLine: String? = null,

    /** 备选开场白，JSON 数组字符串（ST data.alternate_greetings，v5 迁移新增） */
    @ColumnInfo(name = "alternate_greetings")
    val alternateGreetings: String? = null,

    @ColumnInfo(name = "user_perception")
    val userPerception: String? = null,

    @ColumnInfo(name = "scene_type", defaultValue = "private")
    val sceneType: String = "private",

    @ColumnInfo(name = "scene_summary")
    val sceneSummary: String? = null,

    @ColumnInfo(name = "special_content_supplement")
    val specialContentSupplement: String? = null,

    @ColumnInfo(name = "role_reply_length", defaultValue = "200")
    val roleReplyLength: Int = 200,

    @ColumnInfo(name = "role_back_img")
    val roleBackImg: String? = null,

    @ColumnInfo(name = "created_at")
    val createdAt: Long = System.currentTimeMillis(),

    @ColumnInfo(name = "updated_at")
    val updatedAt: Long = System.currentTimeMillis()
)