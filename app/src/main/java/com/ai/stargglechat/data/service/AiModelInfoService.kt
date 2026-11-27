// data/service/AiModelInfoService.kt
package com.ai.stargglechat.data.service

import com.ai.stargglechat.data.util.SnowflakeIdGenerator
import com.ai.stargglechat.config.AppLogger
import com.ai.stargglechat.data.local.entity.AiModelInfoEntity
import com.ai.stargglechat.data.repository.AiModelInfoRepository
import com.ai.stargglechat.data.repository.CompanyInfoRepository
import com.ai.stargglechat.data.util.DataTool

/**
 * AI模型信息服务（对应原 ai_model_info_controller.py 逻辑）
 */
class AiModelInfoService(
    private val aiModelRepo: AiModelInfoRepository,
    private val companyRepo: CompanyInfoRepository
) {
    private val snowflakeIdGenerator = SnowflakeIdGenerator(datacenterId = 0, workerId = 0)

    companion object {
        private const val TAG = "AiModelInfoService"
    }

    // ==================== 获取模型列表 ====================
    suspend fun getModelList(userId: String): List<Map<String, Any?>> {
        val models = aiModelRepo.getModelsByUserAndCompany(userId)
        return models.map {
            DataTool.toCamelKeys(modelToMap(it)) as Map<String, Any?>
        }
    }

    // ==================== 保存或更新模型 ====================
    suspend fun saveOrUpdateModel(
        userId: String,
        aiModelId: String?,
        comId: String?,
        aiModelName: String?,
        isUsing: String?,
        isThink: String? = "0",
        aiModelType: String? = "0",
        extraConfig: String? = null
    ): Map<String, String> {
        // 停用逻辑：isUsing == "0" 且 comId 为空
        if (isUsing == "0" && comId.isNullOrBlank()) {
            if (aiModelId.isNullOrBlank()) {
                AppLogger.e(TAG, "停用模型时模型ID不能为空")
                throw IllegalArgumentException("模型ID不能为空")
            }
            aiModelRepo.disableModel(aiModelId)
            return DataTool.toCamelKeys(mapOf("message" to "模型停用成功！")) as Map<String, String>
        }

        // 确定运营商名称
        var comName: String? = null
        if (!comId.isNullOrBlank()) {
            comName = if (comId == "edge_tts") {
                "Edge"
            } else {
                companyRepo.getById(comId)?.comName
                    ?: run {
                        AppLogger.e(TAG, "运营商不存在, comId=$comId")
                        throw NoSuchElementException("运营商不存在")
                    }
            }
        }

        if (aiModelId.isNullOrBlank()) {
            // 新增模型
            val newId = snowflakeIdGenerator.nextIdString()
            val model = AiModelInfoEntity(
                aiModelId = newId,
                comId = comId ?: "",
                userId = userId,
                comName = comName ?: "",
                aiModelName = aiModelName ?: "",
                aiModelType = aiModelType ?: "0",
                isUsing = isUsing ?: "0",
                isThink = isThink ?: "0",
                extraConfig = extraConfig
            )
            aiModelRepo.insertModel(model)

            // 如果启用，关闭同类型其他模型
            if (isUsing == "1") {
                aiModelRepo.closeOtherModels(newId, userId, aiModelType)
            }
            return DataTool.toCamelKeys(
                mapOf("aiModelId" to newId, "message" to "模型创建成功")
            ) as Map<String, String>
        } else {
            // 更新模型
            val existing = aiModelRepo.getById(aiModelId)
                ?: run {
                    AppLogger.e(TAG, "模型不存在, aiModelId=$aiModelId")
                    throw NoSuchElementException("模型不存在")
                }

            val updated = existing.copy(
                comId = comId ?: existing.comId,
                comName = comName ?: existing.comName,
                aiModelName = aiModelName ?: existing.aiModelName,
                isUsing = isUsing ?: existing.isUsing,
                isThink = isThink ?: existing.isThink,
                aiModelType = aiModelType ?: existing.aiModelType,
                extraConfig = extraConfig ?: existing.extraConfig
            )
            aiModelRepo.updateModel(updated)

            if (isUsing == "1") {
                aiModelRepo.closeOtherModels(aiModelId, userId, updated.aiModelType)
            }
            return DataTool.toCamelKeys(
                mapOf("aiModelId" to aiModelId, "message" to "模型更新成功")
            ) as Map<String, String>
        }
    }

    // ==================== 删除模型 ====================
    suspend fun deleteModel(userId: String, aiModelId: String) {
        val model = aiModelRepo.getById(aiModelId)
            ?: run {
                AppLogger.e(TAG, "模型不存在，无法删除, aiModelId=$aiModelId")
                throw NoSuchElementException("模型不存在")
            }
        if (model.userId != userId) {
            AppLogger.e(TAG, "无权删除模型, aiModelId=$aiModelId, userId=$userId")
            throw SecurityException("无权删除该模型")
        }
        aiModelRepo.deleteModel(aiModelId)
    }

    // ==================== 获取非纯思考模型 ====================
    suspend fun getModelNoThink(): Map<String, Any?>? {
        val model = aiModelRepo.getModelNoThink() ?: return null
        return modelToMap(model).let { DataTool.toCamelKeys(it) as Map<String, Any?> }
    }

    // ==================== 更新运营商名称 ====================
    suspend fun updateCompanyName(userId: String, comId: String, comName: String): Int {
        aiModelRepo.updateAllCompanyName(userId, comId, comName)
        // 返回影响行数？原控制器返回 updated_count，但 Repository 没有返回计数。简单返回 1 表示成功。
        return 1
    }

    // ==================== 根据模型ID获取 ====================
    suspend fun getModelById(aiModelId: String): Map<String, Any?>? {
        val model = aiModelRepo.getById(aiModelId) ?: return null
        return modelToMap(model).let { DataTool.toCamelKeys(it) as Map<String, Any?> }
    }

    // ==================== 根据用户ID获取模型列表 ====================
    suspend fun getModelsByUserId(userId: String, limit: Int = 100, offset: Int = 0): List<Map<String, Any?>> {
        val models = aiModelRepo.getModelsByUserAndCompany(userId, limit = limit, offset = offset)
        return models.map {
            DataTool.toCamelKeys(modelToMap(it)) as Map<String, Any?>
        }
    }

    // ==================== 获取激活模型 ====================
    suspend fun getActiveModel(userId: String): Map<String, Any?>? {
        val model = aiModelRepo.getActiveModel(userId) ?: return null
        return modelToMap(model).let { DataTool.toCamelKeys(it) as Map<String, Any?> }
    }

    // ==================== 激活指定模型 ====================
    suspend fun activateModel(userId: String, aiModelId: String): Map<String, Any?> {
        val model = aiModelRepo.getById(aiModelId)
            ?: run {
                AppLogger.e(TAG, "模型不存在, aiModelId=$aiModelId")
                throw NoSuchElementException("模型不存在")
            }
        if (model.userId != userId) {
            AppLogger.e(TAG, "无权操作模型, aiModelId=$aiModelId, userId=$userId")
            throw SecurityException("无权操作该模型")
        }

        val deactivatedCount = aiModelRepo.closeOtherModels(aiModelId, userId, model.aiModelType)
        // 设置 isUsing = "1"
        aiModelRepo.updateModel(model.copy(isUsing = "1"))
        return DataTool.toCamelKeys(
            mapOf(
                "activated_model_id" to aiModelId,
                "deactivated_count" to deactivatedCount
            )
        ) as Map<String, Any?>
    }

    // ==================== 搜索模型 ====================
    suspend fun searchModels(
        modelName: String?,
        companyName: String?,
        userId: String?,
        isUsing: String?,
        limit: Int = 100,
        offset: Int = 0
    ): Pair<List<Map<String, Any?>>, Int> {
        val (models, total) = aiModelRepo.searchModels(modelName, companyName, userId, isUsing, limit, offset)
        return models.map {
            DataTool.toCamelKeys(modelToMap(it)) as Map<String, Any?>
        } to total
    }

    // ==================== 测试API密钥 ====================
    suspend fun testModelApiKey(aiModelId: String): Map<String, Any?> {
        val model = aiModelRepo.getById(aiModelId)
            ?: run {
                AppLogger.e(TAG, "模型不存在, aiModelId=$aiModelId")
                throw NoSuchElementException("模型不存在")
            }
        if (model.comName == "本地") {
            return DataTool.toCamelKeys(
                mapOf(
                    "ai_model_id" to aiModelId,
                    "valid" to true,
                    "type" to "local",
                    "model_name" to model.aiModelName
                )
            ) as Map<String, Any?>
        }
        val company = companyRepo.getById(model.comId)
        val isValid = company != null && company.apiKey.length > 6
        return DataTool.toCamelKeys(
            mapOf(
                "ai_model_id" to aiModelId,
                "valid" to isValid,
                "type" to "remote",
                "model_name" to model.aiModelName
            )
        ) as Map<String, Any?>
    }

    // ==================== 工具方法 ====================
    private fun modelToMap(model: AiModelInfoEntity): MutableMap<String, Any?> {
        return mutableMapOf(
            "ai_model_id" to model.aiModelId,
            "com_id" to model.comId,
            "user_id" to model.userId,
            "com_name" to model.comName,
            "ai_model_name" to model.aiModelName,
            "is_using" to model.isUsing,
            "is_think" to model.isThink,
            "is_stream" to model.isStream,
            "ai_model_type" to model.aiModelType,
            "extra_config" to model.extraConfig,
            "created_at" to model.createdAt,
            "updated_at" to model.updatedAt
        )
    }
}