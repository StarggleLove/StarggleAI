// data/local/entity/UserPossibleDialogueEntity.kt
package com.ai.stargglechat.data.local.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
/**
 * 回复建议表
 */
@Entity(
    tableName = "user_possible_dialogue",
    indices = [
        Index(value = ["history_id"]),
        Index(value = ["role_id", "user_id"])
    ]
)
data class UserPossibleDialogueEntity(
    @PrimaryKey
    @ColumnInfo(name = "user_possible_dialogue_id")
    val userPossibleDialogueId: String,

    @ColumnInfo(name = "history_id")
    val historyId: String? = null,

    @ColumnInfo(name = "role_id")
    val roleId: String,

    @ColumnInfo(name = "user_id")
    val userId: String,

    @ColumnInfo(name = "system_dialogue")
    val systemDialogue: String? = null,

    @ColumnInfo(name = "user_dialogue")
    val userDialogue: String? = null,

    @ColumnInfo(name = "re_flag", defaultValue = "0")
    val reFlag: String = "0",  // 0 已回复，1 重回中

    @ColumnInfo(name = "created_at")
    val createdAt: Long = System.currentTimeMillis(),

    @ColumnInfo(name = "updated_at")
    val updatedAt: Long = System.currentTimeMillis()
)