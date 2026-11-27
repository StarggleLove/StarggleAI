// data/local/entity/adventure/EntityEventMemoryEntity.kt
package com.ai.stargglechat.data.local.entity.adventure

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * 实体事件记忆表，存储每个实体（NPC/物品/地点/玩家）在每轮对话中发生的关键事件。
 *
 * 与 [RoomRagIndexEntity]（语义 RAG 粗粒度检索）互补：
 * - RAG 适用"类似场景发生过什么"的氛围/话题级查询
 * - entity_event_memory 适用"某实体经历了什么"的事实性回溯查询
 *
 * 由 [extractNarrativeInfo] 在一次 LLM 调用中同时产出 KeyMoment（入 RAG）和
 * EntityEvent（入此表），再经 [recall_memory] 工具在 ReAct Round 1 按需触发检索。
 */
@Entity(
    tableName = "entity_event_memory",
    indices = [
        Index(value = ["entity_name"]),
        Index(value = ["room_id", "scene_id"]),
        Index(value = ["room_history_id"])
    ]
)
data class EntityEventMemoryEntity(
    @PrimaryKey
    @ColumnInfo(name = "event_id")
    val eventId: String,               // Snowflake ID

    @ColumnInfo(name = "room_history_id")
    val roomHistoryId: Int,            // 关联 room_dialogue_history

    @ColumnInfo(name = "room_id")
    val roomId: String,

    @ColumnInfo(name = "scene_id")
    val sceneId: String,

    @ColumnInfo(name = "chat_no")
    val chatNo: String,                // 轮次标识

    @ColumnInfo(name = "entity_name")
    val entityName: String,            // 实体名称（NPC名/物品名/地点名/"玩家"）

    @ColumnInfo(name = "entity_type")
    val entityType: String,            // npc | item | location | player

    @ColumnInfo(name = "event_summary")
    val eventSummary: String,          // 事件摘要（≤50字）

    @ColumnInfo(name = "event_type")
    val eventType: String,             // 受伤|攻击|境界突破|获知信息|获得物品|关系变化|...

    @ColumnInfo(name = "dialogue_round")
    val dialogueRound: Long,           // 轮次序号（用于排序）

    @ColumnInfo(name = "created_at")
    val createdAt: Long = System.currentTimeMillis()
)
