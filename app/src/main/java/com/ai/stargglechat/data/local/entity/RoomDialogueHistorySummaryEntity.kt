// data/local/entity/RoomDialogueHistorySummaryEntity.kt
package com.ai.stargglechat.data.local.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
/**
 * 房间聊天信息总结表
 */
@Entity(
    tableName = "room_dialogue_history_summary",
    indices = [
        Index(value = ["room_id", "user_id"]),
        Index(value = ["scene_id"]),
        Index(value = ["room_id", "user_id", "scene_id"])
    ]
)
data class RoomDialogueHistorySummaryEntity(
    @PrimaryKey
    @ColumnInfo(name = "dialogue_summary_id")
    val dialogueSummaryId: String,

    @ColumnInfo(name = "room_id")
    val roomId: String,

    @ColumnInfo(name = "user_id")
    val userId: String,

    @ColumnInfo(name = "room_history_id")
    val roomHistoryId: String,

    @ColumnInfo(name = "chat_no")
    val chatNo: String,

    @ColumnInfo(name = "scene_id")
    val sceneId: String? = null,

    @ColumnInfo(name = "system_dialogue_summary")
    val systemDialogueSummary: String,

    @ColumnInfo(name = "is_refined", defaultValue = "0")
    val isRefined: String = "0",

    @ColumnInfo(name = "created_at")
    val createdAt: Long = System.currentTimeMillis(),

    @ColumnInfo(name = "updated_at")
    val updatedAt: Long = System.currentTimeMillis()
)