// data/repository/AiModelInfoRepository.kt
package com.ai.stargglechat.data.repository

import com.ai.stargglechat.data.util.SnowflakeIdGenerator
import com.ai.stargglechat.data.local.dao.AiModelInfoDao
import com.ai.stargglechat.data.local.entity.AiModelInfoEntity
import com.ai.stargglechat.data.model.ModelWithCompany
import com.ai.stargglechat.data.util.DataTool

class AiModelInfoRepository(private val aiModelInfoDao: AiModelInfoDao) {
    private val snowflakeIdGenerator = SnowflakeIdGenerator(datacenterId = 0, workerId = 0)
    // ========== 基础操作 ==========
    suspend fun getById(aiModelId: String): AiModelInfoEntity? =
        aiModelInfoDao.getById(aiModelId)

    suspend fun getUserModels(userId: String): List<AiModelInfoEntity> =
        aiModelInfoDao.getUserModels(userId)

    suspend fun insertModel(model: AiModelInfoEntity) =
        aiModelInfoDao.insertModel(model)

    suspend fun updateModel(model: AiModelInfoEntity) =
        aiModelInfoDao.updateModel(model)

    suspend fun deleteModel(aiModelId: String) =
        aiModelInfoDao.deleteModel(aiModelId)

    // ========== 复杂业务 ==========
    suspend fun saveOrUpdateModel(model: AiModelInfoEntity): Result<AiModelInfoEntity> {
        return try {
            val existing = aiModelInfoDao.getById(model.aiModelId)
            if (existing == null) {
                // 新增
                aiModelInfoDao.insertModel(model)
                Result.success(model)
            } else {
                // 更新（保留某些敏感字段处理逻辑）
                val updated = model.copy(
                    createdAt = existing.createdAt, // 不改变创建时间
                    updatedAt = System.currentTimeMillis()
                )
                aiModelInfoDao.updateModel(updated)
                Result.success(updated)
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun disableOtherModels(currentAiModelId: String, userId: String, modelType: String? = null) {
        aiModelInfoDao.disableOtherModels(currentAiModelId, userId, modelType, System.currentTimeMillis())
    }

    suspend fun disableModel(aiModelId: String) {
        aiModelInfoDao.disableModel(aiModelId, System.currentTimeMillis())
    }

    suspend fun updateCompanyName(comId: String, newComName: String) {
        aiModelInfoDao.updateCompanyName(comId, newComName, System.currentTimeMillis())
    }

    suspend fun closeOtherModels(aiModelId: String, userId: String, modelType: String? = null) {
        aiModelInfoDao.closeOtherModels(aiModelId, userId, modelType, System.currentTimeMillis())
    }

    suspend fun updateAllCompanyName(userId: String, comId: String, comName: String) {
        aiModelInfoDao.updateAllCompanyName(userId, comId, comName, System.currentTimeMillis())
    }

    suspend fun deleteByCompanyId(comId: String, userId: String? = null) {
        aiModelInfoDao.deleteByCompanyId(comId, userId)
    }

    suspend fun getModelList(
        aiModelId: String? = null,
        comId: String? = null,
        userId: String? = null,
        aiModelName: String? = null,
        isUsing: String? = null,
        aiModelType: String? = null,
        limit: Int = 100,
        offset: Int = 0
    ): List<AiModelInfoEntity> = aiModelInfoDao.getModelList(aiModelId, comId, userId, aiModelName, isUsing, aiModelType, limit, offset)

    suspend fun getModelNoThink(): AiModelInfoEntity? = aiModelInfoDao.getModelNoThink()

    suspend fun getModelsByUserAndCompany(
        userId: String, comId: String? = null, isUsing: String? = null, limit: Int = 100, offset: Int = 0
    ): List<AiModelInfoEntity> = aiModelInfoDao.getModelsByUserAndCompany(userId, comId, isUsing, limit, offset)

    suspend fun getActiveModel(userId: String): AiModelInfoEntity? = aiModelInfoDao.getActiveModel(userId)

    suspend fun countModelsByUser(userId: String): Int = aiModelInfoDao.countModelsByUser(userId)

    suspend fun searchModels(
        modelName: String?, companyName: String?, userId: String?, isUsing: String?,
        limit: Int = 100, offset: Int = 0
    ): Pair<List<AiModelInfoEntity>, Int> {
        val data = aiModelInfoDao.searchModels(modelName, companyName, userId, isUsing, limit, offset)
        val total = aiModelInfoDao.searchModelsCount(modelName, companyName, userId, isUsing)
        return data to total
    }

    suspend fun checkModelExists(aiModelId: String, userId: String? = null): Boolean =
        aiModelInfoDao.checkModelExists(aiModelId, userId)

    // ========== 纯逻辑（工具方法） ==========
    fun validateApiKey(model: AiModelInfoEntity): Boolean {
        if (model.comName == "本地") return true
        if (model.extraConfig.isNullOrBlank()) return false
        // 这里可以加入真实的 API 验证逻辑，暂返回 true
        return true
    }

    /**
     * 获取模型及其运营商详细信息（联合查询）
     * 对应 Python: get_models_with_company_info
     */
    suspend fun getModelsWithCompanyInfo(userId: String): List<ModelWithCompany> {
        return aiModelInfoDao.getModelsWithCompanyInfo(userId)
    }

    // 可选：提供一个便捷创建模型的方法，自动生成 ai_model_id
    suspend fun createModel(
        comId: String,
        userId: String,
        comName: String,
        aiModelName: String,
        aiModelType: String = "0",
        isUsing: String = "1",
        isThink: String = "0",
        extraConfig: String? = null
    ): AiModelInfoEntity {
        val id = snowflakeIdGenerator.nextIdString() // 根据业务调整生成规则
        val entity = AiModelInfoEntity(
            aiModelId = id,
            comId = comId,
            userId = userId,
            comName = comName,
            aiModelName = aiModelName,
            aiModelType = aiModelType,
            isUsing = isUsing,
            isThink = isThink,
            extraConfig = extraConfig,
            createdAt = System.currentTimeMillis(),
            updatedAt = System.currentTimeMillis()
        )
        aiModelInfoDao.insertModel(entity)
        return entity
    }

    /**
     * 获取当前激活的 TTS 模型（ai_model_type = "2"）
     */
    suspend fun getActiveTtsModel(userId: String): AiModelInfoEntity? {
        return aiModelInfoDao.getActiveModelByType(userId, "2")
    }
}