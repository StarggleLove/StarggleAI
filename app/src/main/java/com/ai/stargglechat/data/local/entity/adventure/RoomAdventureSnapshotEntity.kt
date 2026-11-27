package com.ai.stargglechat.data.local.entity.adventure

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * 冒险模式回合快照实体
 *
 * 在每次 ReAct 循环执行前拍摄完整玩家状态（adventure + assets + tasks）+ 世界独立运转推进态（actor_schemes），
 * "重回"时从快照恢复状态，确保装备、道具、任务与叙事文本同步。
 *
 * actor_schemes 纳入快照的原因：该表是 room 级可变推进态，非 per-record（revokeAiMessage 级联删不到它），
 * 慢速重回（上一轮 6.5 提取已完成）时若不随快照回滚，导演 D 会读到「提前一轮」的谋划基线，造成二次推进。
 */
@Entity(
    tableName = "room_adventure_snapshot",
    indices = [
        Index(value = ["user_id"]),
        Index(value = ["room_id"]),
        Index(value = ["scene_id"])
    ]
)
data class RoomAdventureSnapshotEntity(
    @PrimaryKey
    @ColumnInfo(name = "snapshot_id")
    val snapshotId: String,

    @ColumnInfo(name = "user_id")
    val userId: String,

    @ColumnInfo(name = "room_id")
    val roomId: String,

    @ColumnInfo(name = "scene_id")
    val sceneId: String,

    @ColumnInfo(name = "turn_sequence")
    val turnSequence: Int,

    @ColumnInfo(name = "adventure_snapshot")
    val adventureSnapshot: String,

    @Deprecated("资产已内联到 adventureSnapshot (PlayerStateCache.toSnapshot())，此字段不再使用，保留仅为向后兼容")
    @ColumnInfo(name = "assets_snapshot")
    val assetsSnapshot: String,

    @ColumnInfo(name = "tasks_snapshot")
    val tasksSnapshot: String,

    @ColumnInfo(name = "actor_schemes_snapshot")
    val actorSchemesSnapshot: String? = null,  // 可空：旧快照（迁移前）无此列，恢复时跳过；也为避免迁移带 DEFAULT 触发 Room schema 校验失败

    @ColumnInfo(name = "dungeon_snapshot")
    val dungeonSnapshot: String? = null,  // 可空：完整副本推进态快照（未完结副本整行 JSON），重回时恢复；口径同 actor_schemes_snapshot

    @ColumnInfo(name = "golden_finger_snapshot")
    val goldenFingerSnapshot: String? = null,  // 可空：金手指推进态快照（整行 JSON），重回时恢复；null=恢复点无金手指（恢复时清场）

    @ColumnInfo(name = "outline_snapshot")
    val outlineSnapshot: String? = null,  // 可空：全书大纲推进态快照（整行 JSON，currentRegionIndex 可回滚）；null=旧快照/恢复点无大纲，恢复时跳过不清场（进度允许超前，口径同 golden_finger_snapshot）

    @ColumnInfo(name = "created_at")
    val createdAt: Long = System.currentTimeMillis(),

    @ColumnInfo(name = "updated_at")
    val updatedAt: Long = System.currentTimeMillis()
)
