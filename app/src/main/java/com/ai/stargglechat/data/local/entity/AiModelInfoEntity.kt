// data/local/entity/AiModelInfoEntity.kt
package com.ai.stargglechat.data.local.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * AI大模型信息表
 */
@Entity(
    tableName = "ai_model_info",
    indices = [Index(value = ["ai_model_id", "user_id"], unique = true)]
)
data class AiModelInfoEntity(
    @PrimaryKey
    @ColumnInfo(name = "ai_model_id")
    val aiModelId: String,

    @ColumnInfo(name = "com_id")
    val comId: String,

    @ColumnInfo(name = "user_id")
    val userId: String,

    @ColumnInfo(name = "com_name")
    val comName: String,

    @ColumnInfo(name = "ai_model_name")
    val aiModelName: String,

    @ColumnInfo(name = "ai_model_type", defaultValue = "0")
    val aiModelType: String = "0",

    @ColumnInfo(name = "is_using")
    val isUsing: String,  // "0" 或 "1"

    @ColumnInfo(name = "is_think", defaultValue = "0")
    val isThink: String = "0",

    @ColumnInfo(name = "is_stream", defaultValue = "1")
    val isStream: String = "1",

    @ColumnInfo(name = "extra_config")
    val extraConfig: String? = null,

    @ColumnInfo(name = "created_at")
    val createdAt: Long = System.currentTimeMillis(),

    @ColumnInfo(name = "updated_at")
    val updatedAt: Long = System.currentTimeMillis()
)