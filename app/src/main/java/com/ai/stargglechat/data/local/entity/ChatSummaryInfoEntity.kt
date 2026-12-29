// data/local/entity/ChatSummaryInfoEntity.kt
package com.ai.stargglechat.data.local.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * 单人聊天1v1 聊天记录总结表
 */
@Entity(
    tableName = "chat_summary_info",
    indices = [
        Index(value = ["history_id"]),
        Index(value = ["role_id", "user_id"])
    ]
)
data class ChatSummaryInfoEntity(
    @PrimaryKey
    @ColumnInfo(name = "chat_summary_id")
    val chatSummaryId: String,

    @ColumnInfo(name = "history_id")
    val historyId: String? = null,

    @ColumnInfo(name = "user_id")
    val userId: String? = null,

    @ColumnInfo(name = "role_id")
    val roleId: String? = null,

    @ColumnInfo(name = "system_setting")
    val systemSetting: String,

    @ColumnInfo(name = "refining_data")
    val refiningData: String,

    @ColumnInfo(name = "refining_dialogue")
    val refiningDialogue: String? = null,

    @ColumnInfo(name = "refined_flag", defaultValue = "0")
    val refinedFlag: String = "0", // 0未精炼, 1已精炼, 2精炼中, 3已过期(stale，源消息已改/删，结果被丢弃)

    /** 任务启动时源消息快照的哈希（MemorySourceHash）；写回前校验源仍有效，不符则丢弃晚到结果 */
    @ColumnInfo(name = "source_hash")
    val sourceHash: String? = null,

    @ColumnInfo(name = "created_at")
    val createdAt: Long = System.currentTimeMillis(),

    @ColumnInfo(name = "updated_at")
    val updatedAt: Long = System.currentTimeMillis()
)