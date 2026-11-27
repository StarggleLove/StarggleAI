// data/local/entity/RoomDialogueHistoryEntity.kt
package com.ai.stargglechat.data.local.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
/**
 * 房间历史聊天信息表
 */
@Entity(
    tableName = "room_dialogue_history",
    indices = [
        Index(value = ["room_id", "user_id"]),
        Index(value = ["chat_no"]),
        Index(value = ["room_history_id"])
    ]
)
data class RoomDialogueHistoryEntity(
    @PrimaryKey(autoGenerate = true)
    @ColumnInfo(name = "room_history_id")
    val roomHistoryId: Int = 0,

    @ColumnInfo(name = "room_id")
    val roomId: String,

    @ColumnInfo(name = "user_id")
    val userId: String,

    @ColumnInfo(name = "role_id")
    val roleId: String? = null,

    @ColumnInfo(name = "role_name")
    val roleName: String,

    @ColumnInfo(name = "role_head_img")
    val roleHeadImg: String,

    @ColumnInfo(name = "scene_id")
    val sceneId: String? = null,

    @ColumnInfo(name = "chat_no")
    val chatNo: String,

    @ColumnInfo(name = "user_dialogue")
    val userDialogue: String? = null,

    @ColumnInfo(name = "system_dialogue")
    val systemDialogue: String?, // 原后端 nullable=False，Android 保留非空？Table 定义为 nullable？

    @ColumnInfo(name = "summary_content")
    val summaryContent: String? = null,

    @ColumnInfo(name = "is_success", defaultValue = "1")
    val isSuccess: String = "1",

    @ColumnInfo(name = "dialogue_time")
    val dialogueTime: Long = System.currentTimeMillis(),

    @ColumnInfo(name = "is_sensitive", defaultValue = "0")
    val isSensitive: Int = 0,  // 0/1

    @ColumnInfo(name = "user_content_visible", defaultValue = "1")
    val userContentVisible: Int = 1,  // 0=不可见(触发消息), 1=可见(默认)

    @ColumnInfo(name = "embedding_vector")
    val embeddingVector: String? = null,  // 语义向量(逗号分隔的768维float)，用于RAG检索

    @ColumnInfo(name = "chapter_preview")
    val chapterPreview: String? = null,  // 剧情弧线方向（plot_direction，200-400字），AI对接下来剧情方向的中期规划（替代旧逐章细纲）

    @ColumnInfo(name = "player_snapshot")
    val playerSnapshot: String? = null,  // 冒险模式玩家状态快照（位置/等级/生命/货币/道具/装备/技能/任务），撤回即回滚

    // === 每轮对话结束时的场景级累积状态（撤回即回滚，与对话记录同生命周期） ===

    /** 角色即时状态快照（该轮结束时所有角色的身体特征/着装/手持/位置/表情/环境等） */
    @ColumnInfo(name = "character_snapshot")
    val characterSnapshot: String? = null,

    /** 活跃伏笔列表（该轮结束时已埋下但尚未揭露的伏笔，纯文本每行一条） */
    @ColumnInfo(name = "foreshadowing")
    val foreshadowing: String? = null,

    /** 剧情预告状态（该轮结束时的四步法叙事节奏 JSON：step/duration/content/satisfyingType） */
    @ColumnInfo(name = "plot_preview_state")
    val plotPreviewState: String? = null,

    /** 本轮交互涉及的 NPC roleId 列表（逗号分隔），供下一轮 system prompt 注入补充信息 */
    @ColumnInfo(name = "recent_npc_ids")
    val recentNpcIds: String? = null,

    /** 系统侧审计（reconcileWorldState）发现的上一轮状态一致性违规（每行一条，仅回灌下一轮修正） */
    @ColumnInfo(name = "consistency_warning")
    val consistencyWarning: String? = null,

    /** 主角行动计划（1主线+≤2次线目标 JSON，主/次目标轴心，每轮随导演规划更新，撤回即回滚） */
    @ColumnInfo(name = "player_plan")
    val playerPlan: String? = null,

    /** 细纲节点意图（JSON 数组字符串）：本轮 A2 细纲各节点的未实现意图（复盘C标记已兑现后过滤）。
     * 下一轮导演(A2)仅注入此处，不再注入细纲原文；"[]"=有意图数据但已全兑现，null=legacy 无意图数据 */
    @ColumnInfo(name = "chapter_preview_intents")
    val chapterPreviewIntents: String? = null
)
