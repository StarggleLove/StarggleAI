// data/local/entity/AiPurposeModelEntity.kt
package com.ai.stargglechat.data.local.entity

import androidx.room.ColumnInfo
import androidx.room.Entity

/**
 * 分路模型绑定：purpose -> ai_model_info.ai_model_id。
 *
 * 复合主键 (user_id, purpose) 保证每个用户每路最多一条绑定；
 * purpose 取 [com.ai.stargglechat.config.ServerConfig.PURPOSE_MAIN]（主叙事流）
 * 或 [com.ai.stargglechat.config.ServerConfig.AsyncPurpose] 的 async1..async15。
 *
 * 绑定缺失、目标模型被删除、或目标不是该用户的文本模型时，由
 * [com.ai.stargglechat.network.llm.LlmConfigResolver] 静默回落 is_using=1 的文本模型。
 */
@Entity(tableName = "ai_purpose_model", primaryKeys = ["user_id", "purpose"])
data class AiPurposeModelEntity(
    @ColumnInfo(name = "user_id") val userId: String,
    @ColumnInfo(name = "purpose") val purpose: String,
    @ColumnInfo(name = "ai_model_id") val aiModelId: String,
    @ColumnInfo(name = "updated_at") val updatedAt: Long = System.currentTimeMillis()
)
