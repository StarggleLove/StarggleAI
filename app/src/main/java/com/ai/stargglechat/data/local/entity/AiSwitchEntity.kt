// data/local/entity/AiSwitchEntity.kt
package com.ai.stargglechat.data.local.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.PrimaryKey

/**
 * 开关总控表
 */
@Entity(tableName = "ai_switch")
data class AiSwitchEntity(
    @PrimaryKey
    @ColumnInfo(name = "switch_id")
    val switchId: String,

    @ColumnInfo(name = "switch_value")
    val switchValue: String,

    @ColumnInfo(name = "switch_note")
    val switchNote: String,

    @ColumnInfo(name = "created_at")
    val createdAt: Long = System.currentTimeMillis(),

    @ColumnInfo(name = "updated_at")
    val updatedAt: Long = System.currentTimeMillis()
)