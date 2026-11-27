// data/local/entity/RoomCardEntity.kt
package com.ai.stargglechat.data.local.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
/**
 * 房间卡片表
 */
@Entity(
    tableName = "room_card",
    indices = [
        Index(value = ["user_id"]),
        Index(value = ["scene_type"])
    ]
)
data class RoomCardEntity(
    @PrimaryKey
    @ColumnInfo(name = "room_id")
    val roomId: String,

    @ColumnInfo(name = "user_id")
    val userId: String,

    @ColumnInfo(name = "room_name")
    val roomName: String,

    @ColumnInfo(name = "role_content")
    val roleContent: String? = null,

    @ColumnInfo(name = "user_main_settings")
    val userMainSettings: String? = null,

    @ColumnInfo(name = "room_head_img")
    val roomHeadImg: String? = null,

    @ColumnInfo(name = "room_content")
    val roomContent: String? = null,

    @ColumnInfo(name = "room_opening_line")
    val roomOpeningLine: String? = null,

    @ColumnInfo(name = "scene_type", defaultValue = "private")
    val sceneType: String = "private",

    @ColumnInfo(name = "scene_summary")
    val sceneSummary: String? = null,

    @ColumnInfo(name = "special_content_supplement")
    val specialContentSupplement: String? = null,

    @ColumnInfo(name = "created_at")
    val createdAt: Long = System.currentTimeMillis(),

    @ColumnInfo(name = "updated_at")
    val updatedAt: Long = System.currentTimeMillis(),

    @ColumnInfo(name = "room_type", defaultValue = "normal")
    val roomType: String = "normal",

    @ColumnInfo(name = "tag_list")
    val tagList: String? = null,

    @ColumnInfo(name = "room_power_desc")
    val roomPowerDesc: String? = null
)