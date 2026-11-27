// data/local/entity/UserInfoEntity.kt
package com.ai.stargglechat.data.local.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
/**
 * 用户个人信息表
 */
@Entity(
    tableName = "user_info",
    indices = [
        Index(value = ["login_id"], unique = true),
        Index(value = ["email"], unique = true)
    ]
)
data class UserInfoEntity(
    @PrimaryKey
    @ColumnInfo(name = "user_id")
    val userId: String,

    @ColumnInfo(name = "user_name")
    val userName: String,

    @ColumnInfo(name = "user_head_img")
    val userHeadImg: String,

    @ColumnInfo(name = "user_basic_info")
    val userBasicInfo: String? = null,

    @ColumnInfo(name = "system_settings", defaultValue = "'{沉浸式角色扮演}'")
    val systemSettings: String? = "'{沉浸式角色扮演}'",

    @ColumnInfo(name = "compulsory_settings")
    val compulsorySettings: String? = null,

    @ColumnInfo(name = "ctrl_by_scene", defaultValue = "1")
    val ctrlByScene: Int = 1,

    @ColumnInfo(name = "auto_scroll", defaultValue = "0")
    val autoScroll: Int = 0,

    @ColumnInfo(name = "font_size", defaultValue = "20")
    val fontSize: Int = 20,

    @ColumnInfo(name = "bubble_alpha", defaultValue = "88")
    val bubbleAlpha: Int = 88,

    @ColumnInfo(name = "is_think", defaultValue = "0")
    val isThink: Int = 0,

    @ColumnInfo(name = "reply_length_start", defaultValue = "'1'")
    val replyLengthStart: String? = "'1'",

    @ColumnInfo(name = "reply_length_end", defaultValue = "5000")
    val replyLengthEnd: String? = "5000",

    @ColumnInfo(name = "login_id")
    val loginId: String,

    @ColumnInfo(name = "password", defaultValue = "''")
    @Deprecated("Phase 1 安全加固：密码不再本地明文存储，改用服务端 Token 验证")
    val password: String = "",

    @ColumnInfo(name = "phone")
    val phone: String? = null,

    @ColumnInfo(name = "email")
    val email: String,

    @ColumnInfo(name = "ip_addr", defaultValue = "'127.0.0.1'")
    val ipAddr: String = "127.0.0.1",

    @ColumnInfo(name = "membership_level")
    val membershipLevel: String? = null,

    @ColumnInfo(name = "routing_model_id")
    val routingModelId: String? = null,

    @ColumnInfo(name = "created_at")
    val createdAt: Long = System.currentTimeMillis(),

    @ColumnInfo(name = "updated_at")
    val updatedAt: Long = System.currentTimeMillis()
)