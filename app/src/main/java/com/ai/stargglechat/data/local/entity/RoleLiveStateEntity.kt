// data/local/entity/RoleLiveStateEntity.kt
package com.ai.stargglechat.data.local.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * 单聊角色实时状态表（强状态·单条当前态，对应 Agent Memory 适配的「实时业务表」层）。
 *
 * 每个 role_id + user_id + scene_id 仅一行，fields_json 存全部状态字段
 * （角色名为只读锚点，其余字段允许随剧情改写；字段定义与白名单见 RoleStateSchema）。
 * 历史版本存 memory_change_log（table_name = role_live_state），撤回时按旧值回滚。
 * 属数据表不是日志：场景/角色删除、清空记忆路径需级联物理删除。
 */
@Entity(
    tableName = "role_live_state",
    indices = [
        Index(value = ["role_id", "user_id", "scene_id"])
    ]
)
data class RoleLiveStateEntity(
    @PrimaryKey
    @ColumnInfo(name = "state_id")
    val stateId: String,

    @ColumnInfo(name = "role_id")
    val roleId: String,

    @ColumnInfo(name = "user_id")
    val userId: String,

    @ColumnInfo(name = "scene_id")
    val sceneId: String,

    /** 状态 JSON（固定字段顺序由 RoleStateSchema.toJson 保证） */
    @ColumnInfo(name = "fields_json")
    val fieldsJson: String,

    /** 最近一次更新的批次锚点（= 该次更新任务 ID） */
    @ColumnInfo(name = "batch_id")
    val batchId: String? = null,

    /** 最近一次更新的源消息 user_dialogue_history.history_id */
    @ColumnInfo(name = "source_history_id")
    val sourceHistoryId: String? = null,

    @ColumnInfo(name = "created_at")
    val createdAt: Long = System.currentTimeMillis(),

    @ColumnInfo(name = "updated_at")
    val updatedAt: Long = System.currentTimeMillis()
)
