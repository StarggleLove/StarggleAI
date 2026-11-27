// data/repository/AiPurposeModelRepository.kt
package com.ai.stargglechat.data.repository

import com.ai.stargglechat.data.local.dao.AiPurposeModelDao
import com.ai.stargglechat.data.local.entity.AiPurposeModelEntity

/**
 * 分路模型绑定的读写入口。
 *
 * 只负责「purpose -> 模型 id」的映射存储；目标模型是否存在、是否文本模型、
 * 是否属于该用户，由 [com.ai.stargglechat.network.llm.LlmConfigResolver] 在解析时校验并回落，
 * 这样模型删除/切换不会因为残留绑定而阻断对话。
 */
class AiPurposeModelRepository(private val dao: AiPurposeModelDao) {

    suspend fun getBinding(userId: String, purpose: String): AiPurposeModelEntity? =
        dao.getByPurpose(userId, purpose)

    suspend fun getAll(userId: String): List<AiPurposeModelEntity> =
        dao.getAllByUser(userId)

    suspend fun bind(userId: String, purpose: String, aiModelId: String) {
        dao.upsert(
            AiPurposeModelEntity(
                userId = userId,
                purpose = purpose,
                aiModelId = aiModelId,
                updatedAt = System.currentTimeMillis()
            )
        )
    }

    suspend fun unbind(userId: String, purpose: String) =
        dao.deleteByPurpose(userId, purpose)

    suspend fun clear(userId: String) =
        dao.deleteAllByUser(userId)
}
