// data/local/dao/AiModelInfoDao.kt
package com.ai.stargglechat.data.local.dao

import androidx.room.*
import com.ai.stargglechat.data.local.entity.AiModelInfoEntity
import com.ai.stargglechat.data.model.ModelWithCompany

@Dao
interface AiModelInfoDao {

    // ========== 基础 CRUD ==========
    @Query("SELECT * FROM ai_model_info WHERE ai_model_id = :aiModelId")
    suspend fun getById(aiModelId: String): AiModelInfoEntity?

    @Query("SELECT * FROM ai_model_info WHERE user_id = :userId ORDER BY is_using DESC, ai_model_name ASC")
    suspend fun getUserModels(userId: String): List<AiModelInfoEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertModel(model: AiModelInfoEntity)

    @Update
    suspend fun updateModel(model: AiModelInfoEntity)

    @Query("DELETE FROM ai_model_info WHERE ai_model_id = :aiModelId")
    suspend fun deleteModel(aiModelId: String)

    // ========== 查询（多条件、分页、搜索） ==========
    @Query("""
        SELECT * FROM ai_model_info
        WHERE (:aiModelId IS NULL OR ai_model_id = :aiModelId)
          AND (:comId IS NULL OR com_id = :comId)
          AND (:userId IS NULL OR user_id = :userId)
          AND (:aiModelName IS NULL OR ai_model_name = :aiModelName)
          AND (:isUsing IS NULL OR is_using = :isUsing)
          AND (:aiModelType IS NULL AND ai_model_type != '2' OR ai_model_type = :aiModelType)
        ORDER BY com_name DESC
        LIMIT :limit OFFSET :offset
    """)
    suspend fun getModelList(
        aiModelId: String? = null,
        comId: String? = null,
        userId: String? = null,
        aiModelName: String? = null,
        isUsing: String? = null,
        aiModelType: String? = null,
        limit: Int = Int.MAX_VALUE,
        offset: Int = 0
    ): List<AiModelInfoEntity>

    // ========== 新增：联合查询运营商信息 ==========
    @Query("""
        SELECT 
            am.ai_model_id,
            am.com_id,
            am.user_id,
            am.com_name,
            am.ai_model_name,
            am.ai_model_type,
            am.is_using,
            am.is_think,
            am.extra_config,
            am.created_at,
            am.updated_at,
            cc.com_name AS company_com_name,
            cc.com_url AS com_url,
            cc.api_key AS company_api_key
        FROM ai_model_info am
        LEFT JOIN company_info cc ON am.com_id = cc.com_id
        WHERE am.user_id = :userId
        ORDER BY am.is_using DESC, am.ai_model_name
    """)
    suspend fun getModelsWithCompanyInfo(userId: String): List<ModelWithCompany>

    @Query("SELECT * FROM ai_model_info WHERE is_think IN ('0','2') LIMIT 1")
    suspend fun getModelNoThink(): AiModelInfoEntity?

    @Query("""
        SELECT * FROM ai_model_info
        WHERE user_id = :userId
          AND (:comId IS NULL OR com_id = :comId)
          AND (:isUsing IS NULL OR is_using = :isUsing)
        ORDER BY created_at DESC
        LIMIT :limit OFFSET :offset
    """)
    suspend fun getModelsByUserAndCompany(
        userId: String,
        comId: String? = null,
        isUsing: String? = null,
        limit: Int = 100,
        offset: Int = 0
    ): List<AiModelInfoEntity>

    @Query("SELECT * FROM ai_model_info WHERE user_id = :userId AND is_using = '1' AND ai_model_type = '0' LIMIT 1")
    suspend fun getActiveModel(userId: String): AiModelInfoEntity?

    @Query("SELECT COUNT(*) FROM ai_model_info WHERE user_id = :userId")
    suspend fun countModelsByUser(userId: String): Int

    @Query("""
        SELECT * FROM ai_model_info
        WHERE (:modelName IS NULL OR ai_model_name LIKE '%' || :modelName || '%')
          AND (:companyName IS NULL OR com_name LIKE '%' || :companyName || '%')
          AND (:userId IS NULL OR user_id = :userId)
          AND (:isUsing IS NULL OR is_using = :isUsing)
        ORDER BY created_at DESC
        LIMIT :limit OFFSET :offset
    """)
    suspend fun searchModels(
        modelName: String? = null,
        companyName: String? = null,
        userId: String? = null,
        isUsing: String? = null,
        limit: Int = 100,
        offset: Int = 0
    ): List<AiModelInfoEntity>

    @Query("SELECT COUNT(*) FROM ai_model_info WHERE (:modelName IS NULL OR ai_model_name LIKE '%' || :modelName || '%') AND (:companyName IS NULL OR com_name LIKE '%' || :companyName || '%') AND (:userId IS NULL OR user_id = :userId) AND (:isUsing IS NULL OR is_using = :isUsing)")
    suspend fun searchModelsCount(
        modelName: String? = null,
        companyName: String? = null,
        userId: String? = null,
        isUsing: String? = null
    ): Int

    @Query("SELECT COUNT(*) > 0 FROM ai_model_info WHERE ai_model_id = :aiModelId AND (:userId IS NULL OR user_id = :userId)")
    suspend fun checkModelExists(aiModelId: String, userId: String? = null): Boolean

    // ========== 批量更新/删除 ==========
    @Query("UPDATE ai_model_info SET is_using = '0', updated_at = :timestamp WHERE user_id = :userId AND ai_model_id != :currentAiModelId AND is_using = '1' AND (:modelType IS NULL OR ai_model_type = :modelType)")
    suspend fun disableOtherModels(currentAiModelId: String, userId: String, modelType: String?, timestamp: Long)

    @Query("UPDATE ai_model_info SET is_using = '0', updated_at = :timestamp WHERE ai_model_id = :aiModelId")
    suspend fun disableModel(aiModelId: String, timestamp: Long)

    @Query("UPDATE ai_model_info SET com_name = :newComName, updated_at = :timestamp WHERE com_id = :comId")
    suspend fun updateCompanyName(comId: String, newComName: String, timestamp: Long)

    @Query("""
        UPDATE ai_model_info SET is_using = '0', updated_at = :timestamp
        WHERE ai_model_id != :aiModelId
          AND user_id = :userId
          AND (:modelType IS NULL AND ai_model_type != '2' OR ai_model_type = :modelType)
    """)
    suspend fun closeOtherModels(aiModelId: String, userId: String, modelType: String?, timestamp: Long)

    @Query("""
        UPDATE ai_model_info SET com_name = :comName, updated_at = :timestamp
        WHERE user_id = :userId AND com_id = :comId
    """)
    suspend fun updateAllCompanyName(userId: String, comId: String, comName: String, timestamp: Long)

    @Query("DELETE FROM ai_model_info WHERE com_id = :comId AND (:userId IS NULL OR user_id = :userId)")
    suspend fun deleteByCompanyId(comId: String, userId: String? = null)

    @Query("UPDATE ai_model_info SET com_name = :comName, updated_at = :timestamp WHERE user_id = :userId AND com_id = :comId")
    suspend fun bulkUpdateCompanyName(userId: String, comId: String, comName: String, timestamp: Long)

    @Query("SELECT * FROM ai_model_info WHERE user_id = :userId AND is_using = '1' AND ai_model_type = :modelType LIMIT 1")
    suspend fun getActiveModelByType(userId: String, modelType: String): AiModelInfoEntity?
}