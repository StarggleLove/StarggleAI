// data/local/entity/MemoryChangeLogEntity.kt
package com.ai.stargglechat.data.local.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * 记忆变更日志表（append-only，只增不改不删）。
 *
 * 存储强状态（role_card_scene.user_perception）与长期记忆（user_dialogue_events）的
 * 变更前/后值，对应「日志副表」：为撤回回滚提供旧值，为写入溯源提供 batch_id
 * （= chat_summary_info.chat_summary_id，总结批次锚点）。
 * 回溯查询必须排除 op=DEL 行——回滚写入本身是 DEL，否则二次回滚会选中刚写回的值。
 */
@Entity(
    tableName = "memory_change_log",
    indices = [
        Index(value = ["role_id", "user_id", "scene_id"]),
        Index(value = ["source_history_id"])
    ]
)
data class MemoryChangeLogEntity(
    @PrimaryKey
    @ColumnInfo(name = "log_id")
    val logId: String,

    @ColumnInfo(name = "role_id")
    val roleId: String,

    @ColumnInfo(name = "user_id")
    val userId: String,

    @ColumnInfo(name = "scene_id")
    val sceneId: String? = null,

    /** 被变更的表：user_perception / user_dialogue_event */
    @ColumnInfo(name = "table_name")
    val tableName: String,

    /** 被变更行的主键（scene_id 或 event_id） */
    @ColumnInfo(name = "target_id")
    val targetId: String,

    /** ADD / MOD / DEL */
    @ColumnInfo(name = "op")
    val op: String,

    @ColumnInfo(name = "old_value")
    val oldValue: String? = null,

    @ColumnInfo(name = "new_value")
    val newValue: String? = null,

    /** 血缘：产生这次变更的 user_dialogue_history.history_id */
    @ColumnInfo(name = "source_history_id")
    val sourceHistoryId: String? = null,

    /** 批次锚点：一次总结任务 = chat_summary_info.chat_summary_id */
    @ColumnInfo(name = "batch_id")
    val batchId: String? = null,

    @ColumnInfo(name = "created_at")
    val createdAt: Long = System.currentTimeMillis()
) {
    companion object {
        const val TABLE_PERCEPTION = "user_perception"
        const val TABLE_EVENT = "user_dialogue_event"
        const val TABLE_LIVE_STATE = "role_live_state"
        const val OP_ADD = "ADD"
        const val OP_MOD = "MOD"
        const val OP_DEL = "DEL"
    }
}
