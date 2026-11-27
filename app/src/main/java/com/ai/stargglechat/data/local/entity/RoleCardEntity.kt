// data/local/entity/RoleCardEntity.kt
package com.ai.stargglechat.data.local.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * 角色卡片表 （单人1v1聊天模式）
 */
@Entity(
    tableName = "role_card",
    indices = [
        Index(value = ["user_id"]),
        Index(value = ["scene_type"])
    ]
)
data class RoleCardEntity(
    @PrimaryKey
    @ColumnInfo(name = "role_id")
    val roleId: String,

    @ColumnInfo(name = "user_id")
    val userId: String,

    @ColumnInfo(name = "role_name")
    val roleName: String,

    @ColumnInfo(name = "role_sex")
    val roleSex: String,

    @ColumnInfo(name = "role_age")
    val roleAge: String,

    @ColumnInfo(name = "role_head_img")
    val roleHeadImg: String,

    @ColumnInfo(name = "role_back_img")
    val roleBackImg: String? = null,

    @ColumnInfo(name = "custom_content")
    val customContent: String? = null,

    @ColumnInfo(name = "dialogue_scene")
    val dialogueScene: String? = null,

    @ColumnInfo(name = "opening_line")
    val openingLine: String? = null,

    @ColumnInfo(name = "user_perception")
    val userPerception: String? = null,

    @ColumnInfo(name = "scene_type", defaultValue = "private")
    val sceneType: String = "private",    // private / public

    @ColumnInfo(name = "scene_summary")
    val sceneSummary: String? = null,

    @ColumnInfo(name = "special_content_supplement")
    val specialContentSupplement: String? = null,

    // ========== SillyTavern V2/V3 字段（v5 迁移新增，可空无 DEFAULT）==========
    /** 角色性格概述（ST data.personality） */
    @ColumnInfo(name = "personality")
    val personality: String? = null,

    /** 对话示例，保留 ST 的 <START> 分段约定（ST data.mes_example） */
    @ColumnInfo(name = "mes_example")
    val mesExample: String? = null,

    /** 上下文末尾附加指令（ST data.post_history_instructions） */
    @ColumnInfo(name = "post_history_instructions")
    val postHistoryInstructions: String? = null,

    @ColumnInfo(name = "voice_type")
    val voiceType: String? = null,

    @ColumnInfo(name = "created_at")
    val createdAt: Long = System.currentTimeMillis(),

    @ColumnInfo(name = "updated_at")
    val updatedAt: Long = System.currentTimeMillis()
)