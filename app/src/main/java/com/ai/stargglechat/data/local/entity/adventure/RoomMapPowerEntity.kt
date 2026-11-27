package com.ai.stargglechat.data.local.entity.adventure

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * 冒险模式 - 世界力量体系表
 * 本表已废弃，禁止进行任何操作，实际力量体系设定包含到世界设定内部。
 */
@Entity(
    tableName = "room_map_power",
    indices = [
        Index(value = ["room_id"]),
        Index(value = ["map_id"])
    ]
)
data class RoomMapPowerEntity(
    @PrimaryKey
    @ColumnInfo(name = "power_id")
    val powerId: String,

    @ColumnInfo(name = "room_id")
    val roomId: String,

    @ColumnInfo(name = "map_id")
    val mapId: String,

    //实力等级，例如1-9级
    @ColumnInfo(name = "power_level")
    val powerLevel: Int,
    //实力称谓，例如1级见习魔法师，2级初级魔法师，3级中级魔法师，4级高级魔法师，5级魔导师，6级大魔导师，7级法圣（圣域强者），8级半神（初步掌控规则），9级法神（掌控一条完整规则）。
    @ColumnInfo(name = "power_name")
    val powerName: String,

    //实力描述，破坏力，防御力，速度，智力，反应等等
    @ColumnInfo(name = "power_desc")
    val powerDesc: String? = null,

    //实力获取方式，药剂/修炼/改造/觉醒/灌顶/未知等等，可复合
    @ColumnInfo(name = "acquire_way")
    val acquireWay: String? = null,

    //等级扩展描述，如"四级初阶""四级中阶""四级巅峰"，用于区分同一数值等级内的子阶段
    @ColumnInfo(name = "power_ext")
    val powerExt: String? = null,

    @ColumnInfo(name = "created_at")
    val createdAt: Long = System.currentTimeMillis(),

    @ColumnInfo(name = "updated_at")
    val updatedAt: Long = System.currentTimeMillis()
)
