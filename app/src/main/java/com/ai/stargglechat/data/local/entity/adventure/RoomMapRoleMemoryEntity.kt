package com.ai.stargglechat.data.local.entity.adventure

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * 冒险模式 - NPC 交互记忆表
 *
 * 每轮对话中，NPC 与用户发生实质交互后，提取一条 ~150 字的记忆独立存储。
 * 通过 [historyId] 溯源到具体的 [RoomDialogueHistoryEntity] 消息，
 * 滑动窗口机制（跳过最新5轮 → 取前3轮）控制注入 system prompt 的记忆总量。
 */
@Entity(
    tableName = "room_map_role_memory",
    indices = [
        Index(value = ["role_id"]),
        Index(value = ["history_id"]),
        Index(value = ["room_id", "scene_id"])
    ]
)
data class RoomMapRoleMemoryEntity(
    @PrimaryKey
    @ColumnInfo(name = "role_memory_id")
    val roleMemoryId: String,

    /** 关联 room_map_role_info.roleId */
    @ColumnInfo(name = "role_id")
    val roleId: String,

    /** NPC 名称（冗余，方便查询） */
    @ColumnInfo(name = "role_name")
    val roleName: String,

    @ColumnInfo(name = "room_id")
    val roomId: String,

    @ColumnInfo(name = "scene_id")
    val sceneId: String,

    /** 关联 room_dialogue_history.roomHistoryId，溯源到具体消息 */
    @ColumnInfo(name = "history_id")
    val historyId: Int,

    /** 交互记忆描述，~150字 */
    @ColumnInfo(name = "relation_memory")
    val relationMemory: String,

    @ColumnInfo(name = "created_at")
    val createdAt: Long = System.currentTimeMillis()
)
