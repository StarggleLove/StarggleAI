// data/local/entity/EmbeddingRowRef.kt
package com.ai.stargglechat.data.local.entity

import androidx.room.ColumnInfo

/**
 * 深度记忆召回投影行（非表实体，仅供 [com.ai.stargglechat.data.local.dao.UserDialogueHistoryDao.getEmbeddingRefs]）。
 * 只取向量召回所需四列：命中后注入【往事回忆】需要对话文本，
 * 若只取向量两列则命中行还得整行重读（embedding_vector 是行内最大字段，反而更贵）。
 */
data class EmbeddingRowRef(
    @ColumnInfo(name = "history_id") val historyId: String,
    @ColumnInfo(name = "embedding_vector") val embeddingVector: String,
    @ColumnInfo(name = "user_dialogue") val userDialogue: String?,
    @ColumnInfo(name = "system_dialogue") val systemDialogue: String?
)
