// data/local/entity/TTSTaskEntity.kt
package com.ai.stargglechat.data.local.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.PrimaryKey
/**
 * TTS配置表
 */
@Entity(tableName = "tts_task", indices = [androidx.room.Index(value = ["text_hash", "user_id"])])
data class TTSTaskEntity(
    @PrimaryKey
    @ColumnInfo(name = "task_id")
    val taskId: String,

    @ColumnInfo(name = "user_id")
    val userId: String,

    @ColumnInfo(name = "role_id")
    val roleId: String? = null,

    @ColumnInfo(name = "message_id")
    val messageId: String? = null,

    @ColumnInfo(name = "text_hash")
    val textHash: String,

    @ColumnInfo(name = "text_content")
    val textContent: String,

    @ColumnInfo(name = "voice_provider")
    val voiceProvider: String,

    @ColumnInfo(name = "voice_id")
    val voiceId: String,

    @ColumnInfo(name = "audio_format")
    val audioFormat: String = "mp3",

    @ColumnInfo(name = "audio_data", typeAffinity = ColumnInfo.BLOB)
    val audioData: ByteArray? = null,

    @ColumnInfo(name = "audio_url")
    val audioUrl: String? = null,

    @ColumnInfo(name = "status")
    val status: String = "pending", // pending, processing, completed, failed

    @ColumnInfo(name = "error_msg")
    val errorMsg: String? = null,

    @ColumnInfo(name = "created_at")
    val createdAt: Long = System.currentTimeMillis(),

    @ColumnInfo(name = "completed_at")
    val completedAt: Long? = null
)