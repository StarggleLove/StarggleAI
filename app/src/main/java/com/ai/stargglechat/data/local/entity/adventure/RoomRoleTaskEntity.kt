package com.ai.stargglechat.data.local.entity.adventure

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * 冒险模式- 玩家/房间Ai成员 共同剧情任务表 ，可把user_id填入role_id，地图NPC无法适用此表
 */
@Entity(
    tableName = "room_role_task",
    indices = [
        Index(value = ["room_id"]),
        Index(value = ["scene_id"]),
        Index(value = ["role_id"])
    ]
)
data class RoomRoleTaskEntity(
    @PrimaryKey
    @ColumnInfo(name = "task_id")
    val taskId: String,

    @ColumnInfo(name = "room_id")
    val roomId: String,

    @ColumnInfo(name = "scene_id")
    val sceneId: String,

    @ColumnInfo(name = "role_id")
    val roleId: String,

    //任务发布者，例如主神、某某NPC
    @ColumnInfo(name = "publisher_npc")
    val publisherNpc: String? = null,

    //任务名称
    @ColumnInfo(name = "task_name")
    val taskName: String? = null,

    //任务类型，例如普通/隐藏/主线/特殊等等
    @ColumnInfo(name = "task_type")
    val taskType: String? = null,

    //任务描述
    @ColumnInfo(name = "task_desc")
    val taskDesc: String? = null,

    //任务奖励
    @ColumnInfo(name = "task_reward")
    val taskReward: String? = null,

    //任务惩罚
    @ColumnInfo(name = "task_penalty")
    val taskPenalty: String? = null,

    //任务状态
    @ColumnInfo(name = "task_status")
    val taskStatus: String? = null,

    //任务完成条件
    @ColumnInfo(name = "complete_condition")
    val completeCondition: String? = null,

    // === 条件型任务扩展 ===

    /** 触发类型：ROUND/POWER_LEVEL/ITEM_ACQUIRE/NPC_ACTION/LOCATION_REACH/IDENTITY/MANUAL */
    @ColumnInfo(name = "trigger_type")
    val triggerType: String? = null,

    /** 触发条件 JSON：{"powerLevel":5}/{"item":"玄铁精"}/{"location":"天界之门"} */
    @ColumnInfo(name = "trigger_condition")
    val triggerCondition: String? = null,

    /** 依赖链：此任务在 parentTaskId 完成后才 DORMANT→ACTIVE */
    @ColumnInfo(name = "parent_task_id")
    val parentTaskId: String? = null,

    /** 0=条件满足直接激活, 1=条件满足后仍需用户主动触发 */
    @ColumnInfo(name = "dormant_until_condition", defaultValue = "0")
    val dormantUntilCondition: Int = 0,

    @ColumnInfo(name = "created_at")
    val createdAt: Long = System.currentTimeMillis(),

    @ColumnInfo(name = "updated_at")
    val updatedAt: Long = System.currentTimeMillis()
)
