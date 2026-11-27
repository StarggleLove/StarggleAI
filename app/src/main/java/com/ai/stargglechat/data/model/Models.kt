package com.ai.stargglechat.data.model

import com.google.gson.annotations.SerializedName

// ========== 对话记录 ==========
data class DialogueRecord(
    @SerializedName("historyId") val historyId: String?,
    @SerializedName("userDialogue") val userDialogue: String?,
    @SerializedName("systemDialogue") val systemDialogue: String?,
    @SerializedName("dialogueTime") val dialogueTime: String?,
    @SerializedName("roleHeadImg") val roleHeadImg: String?,
    @SerializedName("roleName") val roleName: String?
)

// ========== 初始化/重置场景的返回结构 ==========
data class GetStartResponse(
    val code: Int,
    val msg: String?,
    val data: StartData?          // 修改：不再是 List，而是一个包含 sceneId 和对话列表的对象
)

data class StartData(
    val sceneId: String?,                 // 场景 ID，初始可能为 null/空
    val dialogueList: List<DialogueRecord>?   // 对话记录列表
)

// ========== 加载更多历史 ==========
data class GetHistoryResponse(
    val code: Int,
    val msg: String?,
    val data: List<DialogueRecord>?      // 保持不变，返回的是记录列表
)

// ========== 发送消息预处理 ==========
data class SendMessagePreResponse(
    val code: Int,
    val msg: String?,
    val data: PreData?
)

data class PreData(
    val historyId: String
)

// ========== 角色卡片 ==========
data class RoleCardResponse(
    val code: Int,
    val msg: String?,
    val data: RoleCardData?
)

data class SaveRoleResponse(
    val code: Int,
    val msg: String?,
    val data: SaveRoleData?
)
data class SaveRoleData(
    val roleId: String?,
    val success: Boolean?
)

data class RoleCardData(
    @SerializedName("roleName") val roleName: String?,
    @SerializedName("roleHeadImg") val roleHeadImg: String?,
    @SerializedName("roleSex") val roleSex: String?,
    @SerializedName("roleAge") val roleAge: String?,
    @SerializedName("sceneType") val sceneType: String?,
    @SerializedName("voiceType") val voiceType: String?,
    @SerializedName("customContent") val customContent: String?,
    @SerializedName("dialogueScene") val dialogueScene: String?,
    @SerializedName("openingLine") val openingLine: String?,
    @SerializedName("specialContentSupplement") val specialContentSupplement: String?,
    @SerializedName("userId") val userId: String?,
    // 保存时需要原值回传的只读字段（saveRoleData 全量覆盖写，缺失会被清空/错位）
    @SerializedName("userPerception") val userPerception: String? = null,
    @SerializedName("sceneSummary") val sceneSummary: String? = null,
    // SillyTavern V2/V3 字段（v5 迁移新增）
    @SerializedName("personality") val personality: String? = null,
    @SerializedName("mesExample") val mesExample: String? = null,
    @SerializedName("postHistoryInstructions") val postHistoryInstructions: String? = null,
    @SerializedName("lorebookEntryCount") val lorebookEntryCount: Int = 0
)

// ========== 用户信息 ==========
data class UserInfoData(
    val userId: String,
    val userName: String?,
    val userHeadImg: String?,
    val userBasicInfo: String?,
    val systemSettings: String?,
    val compulsorySettings: String?,
    val replyLengthEnd: String?
)

data class UserInfoResponse(
    val code: Int,
    val msg: String? = null,
    val data: UserInfoData?
)

// ========== 本地消息模型 ==========
data class ChatMessage(
    val id: String,
    val content: String,
    val type: MessageType,
    val historyId: String? = null,
    val avatarUrl: String = "",
    val timestamp: String = "",
    val isStreaming: Boolean = false,
    val variantCount: Int = 0,   // AI 回复候选变体数（>1 时气泡下显示切换器）
    val variantIndex: Int = 0    // 当前展示的候选下标（0 起）
)

// ========== 背景图 ==========
data class RoleBackgroundData(
    val roleBackImg: String?
)

// ========== 导出聊天记录 ==========
data class ExportHistoryData(
    val roleName: String?,
    val exportTime: String?,
    val messages: List<DialogueRecord>?
)

// ========== 消息类型枚举 ==========
enum class MessageType { USER, AI, SYSTEM }

/**
 * TTS 合成请求体
 */
data class TTSRequest(
    val text: String,               // 必填：要合成的文本
    val userId: String,             // 必填：加密后的用户ID
    val roleId: String = "",        // 可选：角色ID
    val messageId: String? = null,  // 可选：消息ID
    val voiceId: String? = null,    // 可选：指定音色ID，如 "female-warm"
    val provider: String? = null,   // 可选：指定提供商，如 "edge"、"mimo"、"aliyun"
    val speed: Double? = null,      // 可选：语速，默认1.0
    val pitch: Int? = null,         // 可选：音调，范围 -12 ~ 12
    val format: String? = null      // 可选：音频格式，默认 "mp3"
)

data class SceneData(
    val roleName: String?,
    val roleHeadImg: String?,
    val dialogueScene: String?,
    val openingLine: String?,
    val specialContent: String?
)

data class CommonDialogueDTO(
    val userDialogue: String?,
    val systemDialogue: String?
)

data class Dialogue(
    val userDialogue: String?,
    val systemDialogue: String?
)

// 历史对话条目（用于 set_user_data / jl_last_content）
data class PromptDialogueHistory(
    val systemDialogue: String?,
    val userDialogue: String?,
    val isRefined: String? = "0"   // "0" 未精炼，"1" 已精炼
)

// set_user_data 的返回类型
data class UserDialogueData(
    val hisChat: List<CommonDialogueDTO>,   // 已迁移的 DTO
    val roleMem: String,
    val roleName: String,
    val roleId: String
)

// jl_last_content 的返回类型
data class RefinedResult(
    val isDeal: String,            // "0", "1", "2"
    val oldUserContent: String?,
    val unrefinedCount: Int
)

