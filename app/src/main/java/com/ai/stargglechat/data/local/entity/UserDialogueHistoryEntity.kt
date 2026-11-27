// data/local/entity/UserDialogueHistoryEntity.kt
package com.ai.stargglechat.data.local.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
/**
 * 单人1v1聊天模式 聊天记录表
 */
@Entity(
    tableName = "user_dialogue_history",
    indices = [
        Index(value = ["role_id", "user_id", "scene_id"]),
        Index(value = ["history_id"])
    ]
)
data class UserDialogueHistoryEntity(
    @PrimaryKey
    @ColumnInfo(name = "history_id")
    val historyId: String,

    @ColumnInfo(name = "role_id")
    val roleId: String,

    @ColumnInfo(name = "user_id")
    val userId: String,

    @ColumnInfo(name = "scene_id")
    val sceneId: String,

    @ColumnInfo(name = "user_dialogue")
    val userDialogue: String,

    @ColumnInfo(name = "system_dialogue")
    val systemDialogue: String? = null,

    @ColumnInfo(name = "refining_dialogue")
    val refiningDialogue: String? = null,

    @ColumnInfo(name = "dialogue_keywords")
    val dialogueKeywords: String? = null,

    @ColumnInfo(name = "is_success", defaultValue = "1")
    val isSuccess: String = "1",

    @ColumnInfo(name = "is_refined", defaultValue = "0")
    val isRefined: String = "0",

    @ColumnInfo(name = "is_refined_summary", defaultValue = "0")
    val isRefinedSummary: String = "0",

    @ColumnInfo(name = "dialogue_time")
    val dialogueTime: Long = System.currentTimeMillis(), // 毫秒时间戳

    @ColumnInfo(name = "is_sensitive", defaultValue = "0")
    val isSensitive: Int = 0,

    @ColumnInfo(name = "embedding_vector")
    val embeddingVector: String? = null
)