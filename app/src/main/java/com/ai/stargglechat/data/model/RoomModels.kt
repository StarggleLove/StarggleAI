// RoomModels.kt
package com.ai.stargglechat.data.model

import com.google.gson.annotations.SerializedName

// 房间成员（角色）
data class RoomMember(
    @SerializedName("roleId") val roleId: String,
    @SerializedName("roleName") val roleName: String?,
    @SerializedName("roleHeadImg") val roleHeadImg: String?
)

// 聊天记录项（适配房间接口）
data class RoomDialogueRecord(
    @SerializedName("roomHistoryId") val roomHistoryId: String?,
    @SerializedName("userDialogue") val userDialogue: String?,
    @SerializedName("systemDialogue") val systemDialogue: String?,
    @SerializedName("roleId") val roleId: String?,       // 发言角色ID
    @SerializedName("roleName") val roleName: String?,
    @SerializedName("roleHeadImg") val roleHeadImg: String?,
    @SerializedName("chatNo") val chatNo: String?,
    @SerializedName("dialogueTime") val dialogueTime: String?
)

// getRoomStart 响应
data class RoomStartResponse(
    val code: Int,
    val msg: String?,
    val data: List<RoomDialogueRecord>?
)

// getRoomOpeningLine 响应
data class RoomOpeningLineResponse(
    val code: Int,
    val msg: String?,
    val data: Any?   // 改为 Any?，兼容对象和字符串两种格式
)

// 获取房间历史（加载更多）
data class RoomHistoryResponse(
    val code: Int,
    val msg: String?,
    val data: List<RoomDialogueRecord>?
)

// 发送消息响应（旧的非流式）
data class RoomSendResponse(
    val code: Int,
    val msg: String?,
    val data: RoomSendData?
)
data class RoomSendData(
    val reply: List<RoomDialogueRecord>?
)

// 流式发送 SSE 事件数据结构（前端解析的 JSON 行）
data class RoomStreamEvent(
    val type: String?,          // "user_message", "speakers", "error" 等
    val roomHistoryId: String?,
    val speakers: List<RoomMember>?,
    val message: String?,       // 错误消息
    val systemDialogue: String?,
    val roleId: String?,
    val roleName: String?,
    val roleHeadImg: String?,
    val chatNo: String?
)

// 重置记忆响应（通用 BaseResponse）
data class RoomResetResponse(
    val code: Int,
    val msg: String?
)

// 成员列表响应
data class RoomMembersResponse(
    val code: Int,
    val msg: String?,
    val data: List<RoomMember>?
)

// 本地消息模型（适合 UI 展示）
data class RoomMessage(
    val id: String,
    val content: String,
    val type: MessageType,      // 复用 MessageType.USER / AI
    val roomHistoryId: String? = null,
    val roleId: String? = null,       // 仅 AI 消息有
    val roleName: String? = null,
    val roleHeadImg: String? = null,
    val isStreaming: Boolean = false,
    val isError: Boolean = false,          // 新增：标记错误消息
    val snapshotId: String? = null,        // 冒险模式：该消息关联的回合快照 ID
    val timestamp: String = ""
)