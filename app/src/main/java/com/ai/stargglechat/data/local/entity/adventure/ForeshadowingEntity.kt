// data/local/entity/adventure/ForeshadowingEntity.kt
package com.ai.stargglechat.data.local.entity.adventure

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * 伏笔管理表，存储冒险模式中每个伏笔的完整生命周期状态。
 *
 * 伏笔类型体系：
 * - C-SECRET：角色秘密（隐藏身份/过去/动机/能力），回收周期 5-30 轮
 * - W-MYSTERY：世界谜团（世界设定中的未解之谜），回收周期 15-50 轮
 * - R-TENSION：关系张力（角色间的潜在冲突/联盟/背叛可能），回收周期 3-15 轮
 * - I-CLUE：物品线索（物品/装备/道具的特殊来历或隐藏功能），回收周期 5-20 轮
 * - E-THREAT：事件威胁（即将发生的危险/挑战/变故），回收周期 1-8 轮
 * - P-GROWTH：成长伏笔（角色/用户能力的进化方向或瓶颈），回收周期 5-25 轮
 * - M-CLIMAX：中长线名场面伏笔（走向情绪顶点的关系/情感承诺，埋下即供给预告情感温度），回收周期 25 轮，独立配额 1 条
 * - A-ALLY：助力盟约长线（势力/人脉/师承/庇护的可经营盟约线，留意记名—点拨引路—关键时刻施援逐层推进），回收周期 30 轮，独立配额 1 条，允许蛰伏
 * - A-BOON：临时机缘（环境短期窗口/一次性便利，须有窗口边界与后置代价或钓钩），回收周期 10 轮，计入普通配额
 *
 * 生命周期：ACTIVE（活跃） → RESOLVED（已回收）/ FADED（自然失效）/ ESCALATED_TO（升级到新伏笔）
 *
 * 与现有系统的关系：
 * - 每轮后台任务 extractNarrativeInfo 调用 C 产出结构化伏笔列表，写入此表
 * - 下一轮 turnContext 注入时从此表读取，按压力排序后注入
 * - 与 entity_event_memory 互补：recall_memory 可同时查询实体的关联伏笔
 * - 原有 RoomDialogueHistoryEntity.foreshadowing 纯文本字段保留作为冗余备份
 */
@Entity(
    tableName = "adventure_foreshadowing",
    indices = [
        Index(value = ["room_id", "scene_id"]),
        Index(value = ["status"]),
        Index(value = ["planted_round"]),
        Index(value = ["room_history_id"])
    ]
)
data class ForeshadowingEntity(
    @PrimaryKey
    @ColumnInfo(name = "foreshadow_id")
    val foreshadowId: String,              // Snowflake ID

    @ColumnInfo(name = "room_id")
    val roomId: String,

    @ColumnInfo(name = "scene_id")
    val sceneId: String,

    // === 核心内容 ===
    @ColumnInfo(name = "content")
    val content: String,                   // 伏笔描述（≤40字），保持纯文本本质

    @ColumnInfo(name = "full_text")
    val fullText: String? = null,          // 完整设定副本（300-500字）：勾子背后的真实内情/具体设计，
                                           // 供导演排期与正文兑现时忠实复现，无需临场即兴。旧数据/保留项为空，
                                           // 仅在新增伏笔时由调用 C 生成并写入。

    @ColumnInfo(name = "foreshadow_type")
    val foreshadowType: String = "",       // C-SECRET | W-MYSTERY | R-TENSION | I-CLUE | E-THREAT | P-GROWTH | M-CLIMAX | A-ALLY | A-BOON

    // === 生命周期 ===
    @ColumnInfo(name = "status")
    val status: String = "ACTIVE",         // ACTIVE | RESOLVED | FADED | ESCALATED_TO

    @ColumnInfo(name = "planted_round")
    val plantedRound: Long,                // 埋下时的轮次序号

    @ColumnInfo(name = "resolved_round")
    val resolvedRound: Long? = null,       // 回收时的轮次序号

    @ColumnInfo(name = "resolve_type")
    val resolveType: String? = null,       // FULL | PARTIAL | FADE | ESCALATE

    @ColumnInfo(name = "resolve_summary")
    val resolveSummary: String? = null,    // 回收方式的一句话描述（≤60字）

    // === 关联 ===
    @ColumnInfo(name = "parent_foreshadow_id")
    val parentForeshadowId: String? = null, // 伏笔链：从哪个伏笔衍生而来

    @ColumnInfo(name = "escalated_to_id")
    val escalatedToId: String? = null,      // 升级到哪个新伏笔

    @ColumnInfo(name = "dungeon_id")
    val dungeonId: String? = null,          // 所属完整副本（子副本挂树）：C 落库时代码侧打标当前 ACTIVE 副本，不依赖 LLM；旧数据/副本外伏笔为空

    @ColumnInfo(name = "related_entities")
    val relatedEntities: String? = null,    // 关联实体名（逗号分隔），用于联动 entity_event_memory

    // === 优先级信号 ===
    @ColumnInfo(name = "attention_count")
    val attentionCount: Int = 0,            // 用户主动追问次数

    @ColumnInfo(name = "urgency_level")
    val urgencyLevel: Int = 0,              // 0-10 紧迫度，由 LLM 评估

    @ColumnInfo(name = "last_referenced_round")
    val lastReferencedRound: Long? = null,  // 最近一次在叙事中被提及的轮次

    // === 关联对话记录 ===
    @ColumnInfo(name = "room_history_id")
    val roomHistoryId: Int,                 // 关联 room_dialogue_history

    // === 时间戳 ===
    @ColumnInfo(name = "created_at")
    val createdAt: Long = System.currentTimeMillis(),

    @ColumnInfo(name = "updated_at")
    val updatedAt: Long = System.currentTimeMillis()
)
