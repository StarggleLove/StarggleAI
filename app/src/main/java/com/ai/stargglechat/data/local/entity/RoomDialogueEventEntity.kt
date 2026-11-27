// data/local/entity/RoomDialogueEventEntity.kt
package com.ai.stargglechat.data.local.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(
    tableName = "room_dialogue_events",
    indices = [
        Index(value = ["room_id", "user_id"]),
        Index(value = ["scene_id"])
    ]
)
data class RoomDialogueEventEntity(
    @PrimaryKey
    @ColumnInfo(name = "event_id")
    val eventId: String,

    @ColumnInfo(name = "room_id")
    val roomId: String,

    @ColumnInfo(name = "user_id")
    val userId: String,

    @ColumnInfo(name = "scene_id")
    val sceneId: String? = null,

    @ColumnInfo(name = "event_text")
    val eventText: String,

    @ColumnInfo(name = "source_history_id")
    val sourceHistoryId: String?,

    @ColumnInfo(name = "created_at")
    val createdAt: Long = System.currentTimeMillis()
)
