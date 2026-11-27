package com.ai.stargglechat.data.local.entity.adventure

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * 冒险模式 - 世界主要地图表，细小场景不记录，可以理解为当前世界历史记录的参考地图，AI可以生成未知/隐藏地图，或者未被记录的小地方
 */
@Entity(
    tableName = "room_map",
    indices = [
        Index(value = ["room_id"]),
        Index(value = ["parent_map_id"]),
        Index(value = ["room_id", "scene_id"])
    ]
)
data class RoomMapEntity(
    @PrimaryKey
    @ColumnInfo(name = "map_id")
    val mapId: String,

    @ColumnInfo(name = "parent_map_id")
    val parentMapId: String? = null,

    @ColumnInfo(name = "map_level")
    val mapLevel: Int = 0,

    @ColumnInfo(name = "room_id")
    val roomId: String,

    @ColumnInfo(name = "scene_id")
    val sceneId: String = "",

    @ColumnInfo(name = "map_name")
    val mapName: String,

    @ColumnInfo(name = "map_desc")
    val mapDesc: String? = null,

    @ColumnInfo(name = "map_scope")
    val mapScope: String? = null,

    @ColumnInfo(name = "map_first_message")
    val mapFirstMessage: String? = null,

    @ColumnInfo(name = "created_at")
    val createdAt: Long = System.currentTimeMillis(),

    @ColumnInfo(name = "updated_at")
    val updatedAt: Long = System.currentTimeMillis()
)
