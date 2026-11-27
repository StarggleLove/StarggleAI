// data/local/entity/EmotionVectorInfoEntity.kt
package com.ai.stargglechat.data.local.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.PrimaryKey

@Entity(tableName = "emotion_vector_info")
data class EmotionVectorInfoEntity(
    @PrimaryKey
    @ColumnInfo(name = "emotion_id")
    val emotionId: String,

    @ColumnInfo(name = "emotion_name")
    val emotionName: String,

    @ColumnInfo(name = "emotion_type")
    val emotionType: String,        // "01" ～ "15"

    @ColumnInfo(name = "emotion_setting")
    val emotionSetting: String,

    @ColumnInfo(name = "emotion_vector")
    val emotionVector: String,      // 逗号分隔的浮点数，长度 768

    @ColumnInfo(name = "create_at")
    val createAt: Long = System.currentTimeMillis(),

    @ColumnInfo(name = "update_at")
    val updateAt: Long = System.currentTimeMillis()
)