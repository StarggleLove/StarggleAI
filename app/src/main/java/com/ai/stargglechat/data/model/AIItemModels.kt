// AIItemModels.kt
package com.ai.stargglechat.data.model

//========== 角色卡片 ==========
data class RoleCardItem(
    val roleId: String,
    val roleName: String,
    val roleAge: String? = null,
    val roleSex: String? = null,
    val customContent: String? = null,
    val roleHeadImg: String? = null
)

//========== 聊天室卡片 ==========
data class RoomCardItem(
    val roomId: String,
    val roomName: String,
    val roomHeadImg: String? = null,
    val roomOpeningLine: String? = null,
    val memberCount: String? = null,
    val tagList: String? = null
)

//========== 我的项目（角色聊天 / 聊天室聊天） ==========
data class MyItemCard(
    val type: String? = null,          // "role" 或 "room"
    val roleId: String? = null,
    val roomId: String? = null,
    val sceneId: String? = null,
    val roleName: String? = null,
    val roomName: String? = null,
    val roleHeadImg: String? = null,
    val roomHeadImg: String? = null,
    val lastMessage: String? = null,
    val lastChatTime: String? = null,
    val chatCount: Int? = null,
    val memberCount: Int? = null
)

//========== API 响应具体数据 ==========
data class GetAllCharacterData(
    val roleCards: List<RoleCardItem>
)

data class GetRoomInfoData(
    val rooms: List<RoomCardItem>
)

data class SearchRoleData(
    val roleCards: List<RoleCardItem>
)

data class SearchRoomData(
    val rooms: List<RoomCardItem>
)

data class MyRolesAndRoomsData(
    val roleChatData: List<MyItemCard>?,
    val roomChatData: List<MyItemCard>?,
    val roleData: List<RoleCardItem>?,
    val roomData: List<RoomCardItem>?
)

//========== 登录/注册请求 ==========
data class AuthRequest(
    val loginId: String? = null,
    val phone: String? = null,
    val password: String,
    val email: String? = null,
    val userName: String? = null
)

//========== 登录响应（对应后端 /verifyPassword） ==========
data class AuthResponse(
    val code: Int,
    val msg: String? = null,
    val data: AuthResult? = null          // 外层 data
)

data class AuthResult(
    val success: String? = null,          // "true" / "false"
    val message: String? = null,          // 提示信息
    val data: AuthUserData? = null        // 真正的用户数据
)

data class AuthUserData(
    val userId: String? = null,           // 加密后的用户ID
    val userName: String? = null,
    val userHeadImg: String? = null,
    val loginId: String? = null,
    val phone: String? = null,
    val email: String? = null,
    // 其他字段可后续按需添加
)

//========== 注册响应 ==========
data class RegisterResponse(
    val code: Int,
    val msg: String? = null,
    val data: Any? = null          // 成功时可能有数据，失败时msg有用
)