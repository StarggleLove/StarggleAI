// data/local/entity/UserDialogueEventEntity.kt
package com.ai.stargglechat.data.local.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * 单人 1v1 聊天事件时间线表（三层记忆模型的 Tier 1，复刻 room_dialogue_events 语义）。
 *
 * 只追加、单行不可变；由总结任务（RoleContentSummaryService mode1）在每轮总结时从新对话中
 * 提取关键事实写入，供下一次总结 prompt 的 <event_timeline> 段注入，
 * 使滚动认知（user_perception）可以从事实时间线重建而非单槽覆盖。
 *
 * 注意与 [RoomDialogueEventEntity]（群聊房间）互不通用：
 * 本表按 role_id+user_id 索引，source_history_id 溯源 user_dialogue_history（TEXT 雪花 ID）；
 * 备份重映射引擎（WorkRemapEngine）按 room_id 列过滤，本表不进作品备份域。
 */
@Entity(
    tableName = "user_dialogue_events",
    indices = [
        Index(value = ["role_id", "user_id"]),
        Index(value = ["scene_id"])
    ]
)
data class UserDialogueEventEntity(
    @PrimaryKey
    @ColumnInfo(name = "event_id")
    val eventId: String,

    @ColumnInfo(name = "role_id")
    val roleId: String,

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
