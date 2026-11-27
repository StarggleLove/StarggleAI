// data/local/entity/RoomMemberEntity.kt
package com.ai.stargglechat.data.local.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
/**
 * 房间成员（非玩家）信息表
 */
@Entity(
    tableName = "room_members",
    primaryKeys = ["role_id", "room_id"],   // 复合主键
    indices = [
        Index(value = ["room_id"]),
        Index(value = ["role_id"])
    ]
)
data class RoomMemberEntity(
    @ColumnInfo(name = "role_id")
    val roleId: String,

    @ColumnInfo(name = "room_id")
    val roomId: String,

    @ColumnInfo(name = "role_name")
    val roleName: String,

    @ColumnInfo(name = "role_head_img")
    val roleHeadImg: String,

    @ColumnInfo(name = "user_id")
    val userId: String,

    @ColumnInfo(name = "created_at")
    val createdAt: Long = System.currentTimeMillis(),

    @ColumnInfo(name = "updated_at")
    val updatedAt: Long = System.currentTimeMillis()
)