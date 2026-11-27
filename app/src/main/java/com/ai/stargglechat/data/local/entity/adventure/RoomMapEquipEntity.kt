package com.ai.stargglechat.data.local.entity.adventure

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * 本表已废弃，禁止进行任何操作
 */
@Entity(
    tableName = "room_map_equip",
    indices = [
        Index(value = ["room_id"]),
        Index(value = ["map_id"])
    ]
)
data class RoomMapEquipEntity(
    @PrimaryKey
    @ColumnInfo(name = "equip_id")
    val equipId: String,

    @ColumnInfo(name = "room_id")
    val roomId: String,

    @ColumnInfo(name = "map_id")
    val mapId: String,

    //装备名称
    @ColumnInfo(name = "equip_name")
    val equipName: String,

    //装备描述
    @ColumnInfo(name = "equip_desc")
    val equipDesc: String? = null,

    //获取方式，怪物NPC掉落/制作/合成/赠与/任务/拾取等等，可复合
    @ColumnInfo(name = "acquire_type")
    val acquireType: String? = null,

    @ColumnInfo(name = "created_at")
    val createdAt: Long = System.currentTimeMillis(),

    @ColumnInfo(name = "updated_at")
    val updatedAt: Long = System.currentTimeMillis()
)
