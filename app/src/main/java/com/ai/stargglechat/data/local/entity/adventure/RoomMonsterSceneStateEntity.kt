package com.ai.stargglechat.data.local.entity.adventure

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index

/**
 * 废弃表
 * 冒险模式 - 怪物场景状态表
 *
 * 存储每个场景中怪物的可变状态（如死亡），与 [RoomMapMonsterEntity] 模板数据分离。
 * 模板数据由云端刷新更新（所有场景共享），场景状态由 AI 剧情驱动独立写入。
 *
 * 查询时合并：模板属性（名称/等级/掉落）取 [RoomMapMonsterEntity]，
 * 场景状态（roleStatus）优先取本表，不存在则回退为模板默认值。
 */
@Entity(
    tableName = "room_monster_scene_state",
    primaryKeys = ["monster_id", "room_id", "scene_id"],
    indices = [
        Index(value = ["room_id"]),
        Index(value = ["scene_id"]),
        Index(value = ["room_id", "scene_id"])
    ]
)
data class RoomMonsterSceneStateEntity(
    @ColumnInfo(name = "monster_id")
    val monsterId: String,

    @ColumnInfo(name = "room_id")
    val roomId: String,

    @ColumnInfo(name = "scene_id")
    val sceneId: String,

    /** 怪物在本场景中的状态：健康/轻伤/重伤/昏迷/死亡/濒死等 */
    @ColumnInfo(name = "role_status")
    val roleStatus: String? = null,

    @ColumnInfo(name = "created_at")
    val createdAt: Long = System.currentTimeMillis(),

    @ColumnInfo(name = "updated_at")
    val updatedAt: Long = System.currentTimeMillis()
)
