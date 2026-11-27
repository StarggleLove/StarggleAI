// data/local/entity/RoomCardSceneEntity.kt
package com.ai.stargglechat.data.local.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
/**
 * 房间场景卡片表
 */
@Entity(
    tableName = "room_card_scene",
    indices = [
        Index(value = ["user_id"]),
        Index(value = ["room_id"])
    ]
)
data class RoomCardSceneEntity(
    @PrimaryKey
    @ColumnInfo(name = "scene_id")
    val sceneId: String,

    @ColumnInfo(name = "user_id")
    val userId: String,

    @ColumnInfo(name = "room_id")
    val roomId: String,

    @ColumnInfo(name = "user_main_settings")
    val userMainSettings: String? = null,

    @ColumnInfo(name = "dialogue_scene")
    val dialogueScene: String? = null,

    @ColumnInfo(name = "opening_line")
    val openingLine: String? = null,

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

    @ColumnInfo(name = "room_head_img")
    val roomHeadImg: String? = null,

    @ColumnInfo(name = "role_back_img")
    val roleBackImg: String? = null,

    @ColumnInfo(name = "scene_bot_reply_length", defaultValue = "2500")
    val sceneBotReplyLength: Int? = 2500,

    @ColumnInfo(name = "role_reply_length")
    val roleReplyLength: Int? = null,

    @ColumnInfo(name = "brainstorm_switch", defaultValue = "0")
    val brainstormSwitch: Int = 0,

    @ColumnInfo(name = "tag_list")
    val tagList: String? = null,

    @ColumnInfo(name = "role_desc")
    val roleDesc: String? = null,

    /**
     * L0 基石记忆：记录用户如何进入这个世界/场景的核心叙事摘要。
     * 首次对话后由 AI 自动生成，后续所有轮次永久注入 system prompt，防止遗忘核心入场设定。
     */
    @ColumnInfo(name = "foundation_memory")
    val foundationMemory: String? = null,

    /**
     * 叙事分支方向：每轮对话后由 AI 根据当前上下文生成的两个可能的剧情发展方向。
     * 注入下一轮 system prompt，为叙事模型提供方向感，防止无目的乱写。
     * 每轮覆盖更新。格式：纯文本，两个方向各一行。
     */
    /**
     * 活跃伏笔列表：当前故事中已埋下但尚未揭露的伏笔。
     * 每轮对话后由 AI 全量更新（去旧加新），注入下一轮 system prompt，
     * 让叙事模型知道哪些悬念未解、哪些线索需要回收，防止伏笔遗忘或剧情断裂。
     * 格式：纯文本，每行一条伏笔，无伏笔时为空或 null。
     */
    @ColumnInfo(name = "foreshadowing")
    val foreshadowing: String? = null,

    /**
     * 角色即时状态快照：记录上一轮叙事结束时角色的身体特征、着装、手持物品、姿态/动作、
     * 具体方位、表情/情绪、周围环境等细粒度即时状态。
     * 每轮对话后由 AI 从叙事正文中提取并全量覆盖更新，注入下一轮 system prompt，
     * 防止 LLM 在长上下文中因注意力衰减而产生外观/状态矛盾（如红发变黑发、牛仔裤变裙摆）。
     * 格式：中文自然语言文本，包含 appearance/attire/heldItems/pose/locationDetail/expression/surroundings 等维度。
     */
    @ColumnInfo(name = "character_snapshot")
    val characterSnapshot: String? = null,

    /**
     * 剧情指导状态：导演给下一轮单轮正文的执导说明（原剧情预告，plot_preview 字段名保留）。
     * 每轮对话后由 AI 更新，注入下一轮 prompt 引导叙事节奏。
     *
     * 格式：JSON 字符串，包含 step/duration/content/satisfyingType（另含 chapterTitle/userPreference/selfCheck，climaxTier/climaxMeta 由代码层注入）字段。
     * - step: 当前步进（1=铺垫因子, 2=触发事件, 3=事件高潮和爽点, 4=结算休整）
     * - duration: 当前步已持续回合数
     * - content: 剧情指导正文（500-1000字执导说明：本轮主题/场景与登场角色/叙事核心事件/核心锚点/节拍设计/情绪节奏/伏笔处置(可选)/主角决策点/悬念卡点）
     * - satisfyingType: 目标爽点/高潮类型（硬实力提升：境界突破/能力蜕变/修炼顿悟 | 研究性突破：功法/技巧/法则/技艺/职业突破 | 战斗 | 奇遇机缘 | 情感爆发 | 生死突破/极限逃生 | 逆天改命 | 重大转折 | 揭示秘密 | 生离死别 | 计划权谋 | 剧情反转）
     */
    @ColumnInfo(name = "plot_preview_state")
    val plotPreviewState: String? = null,

    /**
     * 世界核心力量体系描述：记录当前场景/世界的实力等级体系定义。
     * 从 room_card 同步而来，用于在 system prompt 中注入力量体系锚定信息。
     */
    @ColumnInfo(name = "room_power_desc")
    val roomPowerDesc: String? = null
)
