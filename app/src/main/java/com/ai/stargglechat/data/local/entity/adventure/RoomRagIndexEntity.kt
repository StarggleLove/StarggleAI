package com.ai.stargglechat.data.local.entity.adventure

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * 冒险模式 - RAG 语义检索多粒度索引表
 *
 * 将每轮 AI 叙事回复拆分为多个自包含的语义片段（chunk），
 * 每个片段携带实体标签（NPC名/物品/地点）、关键词和向量嵌入，实现多粒度语义检索。
 *
 * 检索流程：
 *   1. 关键词预筛（SQL LIKE npc_names/item_tags/location_tags）
 *   2. Dense 语义匹配（cosine similarity over embedding_vector）
 *   3. 混合打分 + 时间衰减
 */
@Entity(
    tableName = "room_rag_index",
    indices = [
        Index(value = ["room_id", "scene_id"]),
        Index(value = ["room_history_id"]),
        Index(value = ["chat_no"])
    ]
)
data class RoomRagIndexEntity(
    @PrimaryKey
    @ColumnInfo(name = "chunk_id")
    val chunkId: String,

    /** 关联 room_dialogue_history.roomHistoryId */
    @ColumnInfo(name = "room_history_id")
    val roomHistoryId: Int,

    @ColumnInfo(name = "room_id")
    val roomId: String,

    @ColumnInfo(name = "scene_id")
    val sceneId: String,

    /** 轮次标识（snowflake ID），关联 room_dialogue_history.chatNo */
    @ColumnInfo(name = "chat_no")
    val chatNo: String,

    /** 自包含语义片段文本（100-200字），脱离原文可独立理解 */
    @ColumnInfo(name = "chunk_text")
    val chunkText: String,

    /**
     * 片段类型：
     *   npc_interaction - NPC与用户的实质性双向交互
     *   event - 重要剧情事件（战斗、发现、转折）
     *   location_change - 场景/位置变化
     *   item_change - 物品获得/失去/使用/交易
     *   revelation - 重要信息揭示（秘密、线索、世界观认知）
     */
    @ColumnInfo(name = "chunk_type")
    val chunkType: String,

    /** 涉及 NPC 名称，逗号分隔（SQL LIKE 预筛用） */
    @ColumnInfo(name = "npc_names")
    val npcNames: String? = null,

    /** 发生地点标签，逗号分隔 */
    @ColumnInfo(name = "location_tags")
    val locationTags: String? = null,

    /** 涉及物品名称，逗号分隔 */
    @ColumnInfo(name = "item_tags")
    val itemTags: String? = null,

    /** 核心概念关键词 3-5 个，逗号分隔 */
    @ColumnInfo(name = "keywords")
    val keywords: String? = null,

    /** 768维语义向量，逗号分隔的 float 字符串 */
    @ColumnInfo(name = "embedding_vector")
    val embeddingVector: String? = null,

    /** 对话时间戳（毫秒），用于时间衰减计算 */
    @ColumnInfo(name = "dialogue_time")
    val dialogueTime: Long = System.currentTimeMillis()
)
