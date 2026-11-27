package com.ai.stargglechat.data.local.entity

import androidx.room.Entity
import androidx.room.PrimaryKey

@Entity(tableName = "embedding_vector")
data class EmbeddingVectorEntity(
    @PrimaryKey val id: String,        // 可以是 "role:{roleId}" 或 "history:{historyId}"
    val vectorBlob: ByteArray,         // float 数组序列化后的 blob
    val createdAt: Long
)