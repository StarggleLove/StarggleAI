// data/local/entity/RoleTTSVoiceEntity.kt
package com.ai.stargglechat.data.local.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.PrimaryKey

/**
 * 角色音色配置表
 */
@Entity(tableName = "role_tts_voice")
data class RoleTTSVoiceEntity(
    @PrimaryKey(autoGenerate = true)
    @ColumnInfo(name = "id")
    val id: Int = 0,

    @ColumnInfo(name = "role_id")
    val roleId: String,

    @ColumnInfo(name = "user_id")
    val userId: String,

    @ColumnInfo(name = "provider")
    val provider: String,

    @ColumnInfo(name = "voice_id")
    val voiceId: String,

    @ColumnInfo(name = "voice_name")
    val voiceName: String? = null,

    @ColumnInfo(name = "extra_config")
    val extraConfig: String? = null, // JSON string

    @ColumnInfo(name = "created_at")
    val createdAt: Long = System.currentTimeMillis(),

    @ColumnInfo(name = "updated_at")
    val updatedAt: Long = System.currentTimeMillis()
)