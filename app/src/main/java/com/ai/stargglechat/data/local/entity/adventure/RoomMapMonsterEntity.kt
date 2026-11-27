package com.ai.stargglechat.data.local.entity.adventure

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * 本表已废弃，禁止进行任何操作
 */
@Entity(
    tableName = "room_map_monster",
    indices = [
        Index(value = ["room_id"]),
        Index(value = ["map_id"])
    ]
)
data class RoomMapMonsterEntity(
    @PrimaryKey
    @ColumnInfo(name = "monster_id")
    val monsterId: String,

    @ColumnInfo(name = "map_id")
    val mapId: String,

    @ColumnInfo(name = "room_id")
    val roomId: String,

    //怪物名称
    @ColumnInfo(name = "monster_name")
    val monsterName: String,

    //怪物类型
    @ColumnInfo(name = "monster_type")
    val monsterType: String? = null,

    //怪物资料描述
    @ColumnInfo(name = "monster_desc")
    val monsterDesc: String? = null,

    //怪物实力等级
    @ColumnInfo(name = "power_level")
    val powerLevel: Int? = null,

    //可掉落列表，装备、道具、材料、特殊物品、皮毛、血液、晶核等等，可复合
    @ColumnInfo(name = "drop_list")
    val dropList: String? = null,

    //角色健康状态：健康/轻伤/重伤/昏迷/死亡/濒死等（与 room_map_role_info.roleStatus 对齐）
    @ColumnInfo(name = "role_status")
    val roleStatus: String? = null,

    @ColumnInfo(name = "created_at")
    val createdAt: Long = System.currentTimeMillis(),

    @ColumnInfo(name = "updated_at")
    val updatedAt: Long = System.currentTimeMillis()
)
