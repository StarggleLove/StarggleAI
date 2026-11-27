//// data/local/entity/RoomMemberSceneDataEntity.kt
//package com.ai.stargglechat.data.local.entity
//
//import androidx.room.ColumnInfo
//import androidx.room.Entity
//import androidx.room.Index
//
///**
// * 房间AI成员（非玩家）场景机制数据表（已废弃，所有功能由RoomMapRoleInfoEntity承担）
// * 仅维护装备/道具/任务/能力等机制数据，角色设定由 RoomMapRoleInfoEntity 统一管理
// */
//@Entity(
//    tableName = "room_member_scene_data",
//    primaryKeys = ["scene_id", "room_id", "role_id"],
//    indices = [
//        Index(value = ["scene_id"]),
//        Index(value = ["room_id"]),
//        Index(value = ["role_id"]),
//        Index(value = ["user_id"])
//    ]
//)
//data class RoomMemberSceneDataEntity(
//    @ColumnInfo(name = "scene_id")
//    val sceneId: String,
//
//    @ColumnInfo(name = "room_id")
//    val roomId: String,
//
//    @ColumnInfo(name = "role_id")
//    val roleId: String,
//
//    @ColumnInfo(name = "user_id")
//    val userId: String,
//
//    //角色当前所在场景位置描述
//    @ColumnInfo(name = "role_scene")
//    val roleScene: String? = null,
//
//    //角色任务名称
//    @ColumnInfo(name = "role_task")
//    val roleTask: String? = null,
//
//    //角色道具列表
//    @ColumnInfo(name = "role_items")
//    val roleItems: String? = null,
//
//    //角色实力等级
//    @ColumnInfo(name = "role_level")
//    val roleLevel: String? = null,
//
//    //角色能力/技能
//    @ColumnInfo(name = "role_ability")
//    val roleAbility: String? = null,
//
//    @ColumnInfo(name = "created_at")
//    val createdAt: Long = System.currentTimeMillis(),
//
//    @ColumnInfo(name = "updated_at")
//    val updatedAt: Long = System.currentTimeMillis()
//)
