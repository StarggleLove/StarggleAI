// data/local/entity/UserDialogueHistorySummaryEntity.kt
package com.ai.stargglechat.data.local.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
/**
 * 单人1v1聊天模式 聊天小结 记录表
 */
@Entity(
    tableName = "user_dialogue_history_summary",
    indices = [
        Index(value = ["history_id"]),
        Index(value = ["role_id", "user_id"])
    ]
)
data class UserDialogueHistorySummaryEntity(
    @PrimaryKey
    @ColumnInfo(name = "user_summary_id")
    val userSummaryId: String,

    @ColumnInfo(name = "summary_type")
    val summaryType: String,  // 0-内容总结精炼, 1-内容浓缩精炼

    @ColumnInfo(name = "history_id")
    val historyId: String,

    @ColumnInfo(name = "user_id")
    val userId: String,

    @ColumnInfo(name = "role_id")
    val roleId: String,

    @ColumnInfo(name = "user_refining_dialogue")
    val userRefiningDialogue: String? = null,

    @ColumnInfo(name = "created_at")
    val createdAt: Long = System.currentTimeMillis(),

    @ColumnInfo(name = "updated_at")
    val updatedAt: Long = System.currentTimeMillis()
)