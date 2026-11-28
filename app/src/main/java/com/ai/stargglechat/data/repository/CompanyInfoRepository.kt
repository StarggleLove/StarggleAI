// data/repository/CompanyInfoRepository.kt
package com.ai.stargglechat.data.repository

import androidx.room.RoomDatabase
import androidx.room.withTransaction
import com.ai.stargglechat.data.util.SnowflakeIdGenerator
import com.ai.stargglechat.data.local.dao.CompanyInfoDao
import com.ai.stargglechat.data.local.encryption.SecureStorage
import com.ai.stargglechat.data.local.entity.CompanyInfoEntity
import com.ai.stargglechat.data.util.DataTool

class CompanyInfoRepository(
    private val dao: CompanyInfoDao,
    // 关联模型仓库，用于级联更新/删除
    private val aiModelRepo: AiModelInfoRepository? = null,
    // 注入后删除运营商时关联模型与主行同事务（为 null 维持逐条写）
    private val db: RoomDatabase? = null
) {
    private val snowflakeIdGenerator = SnowflakeIdGenerator(datacenterId = 0, workerId = 0)

    /**
     * 从 SecureStorage 注入真实 API Key（替代 DB 中的占位标记）
     */
    private fun hydrateApiKey(entity: CompanyInfoEntity): CompanyInfoEntity {
        val realKey = SecureStorage.getApiKey(entity.comId)
        return if (realKey != null) entity.copy(apiKey = realKey) else entity
    }

    /** 获取单个（已注入真实 API Key） */
    suspend fun getById(comId: String): CompanyInfoEntity? {
        val entity = dao.getById(comId) ?: return null
        return hydrateApiKey(entity)
    }

    /** 获取用户所有运营商（已注入真实 API Key） */
    suspend fun getByUserId(userId: String): List<CompanyInfoEntity> {
        return dao.getByUserId(userId).map { hydrateApiKey(it) }
    }

    suspend fun getByComName(comName: String): CompanyInfoEntity? {
        val entity = dao.getByComName(comName) ?: return null
        return hydrateApiKey(entity)
    }

    suspend fun getByConditions(
        userId: String? = null,
        comName: String? = null,
        limit: Int = 100,
        offset: Int = 0
    ): List<CompanyInfoEntity> {
        return dao.getByConditions(userId, comName, limit, offset).map { hydrateApiKey(it) }
    }

    /**
     * 搜索运营商（分页），返回结果列表与总记录数
     * @param userId 用户 ID（可选）
     * @param comName 运营商名称关键字（可选）
     * @param limit 每页条数
     * @param offset 偏移量
     * @return Pair<List<CompanyInfoEntity>, Int>
     */
    suspend fun search(
        userId: String? = null,
        comName: String? = null,
        limit: Int = 100,
        offset: Int = 0
    ): Pair<List<CompanyInfoEntity>, Int> {
        val list = dao.getByConditions(userId, comName, limit, offset)
        val total = dao.countByConditions(userId, comName)
        return list to total
    }

    /**
     * 创建运营商
     * 若 comId 为空则自动生成。
     * API Key 加密存入 SecureStorage，Room DB 只存 "SECURE" 标记。
     */
    suspend fun createCompany(
        userId: String,
        comName: String,
        comUrl: String,
        apiKey: String = "",
        comId: String? = null
    ): CompanyInfoEntity {
        val id = comId ?: snowflakeIdGenerator.nextIdString()
        // 真实 Key → SecureStorage（加密存储）
        if (apiKey.isNotBlank()) {
            SecureStorage.storeApiKey(id, apiKey)
        }
        // DB 存标记（非明文）
        val entity = CompanyInfoEntity(
            comId = id,
            userId = userId,
            comName = comName,
            comUrl = comUrl,
            apiKey = if (apiKey.isNotBlank()) "SECURE" else "",
            createdAt = System.currentTimeMillis(),
            updatedAt = System.currentTimeMillis()
        )
        dao.insert(entity)
        return entity.copy(apiKey = apiKey)  // 返回时注入真实 Key
    }

    /**
     * 更新运营商信息
     * 注意：不更新 comId, userId; apiKey 传入完整值，不处理掩码。
     * 真实 API Key 加密存入 SecureStorage，Room DB 只存 "SECURE" 标记。
     */
    suspend fun updateCompany(
        comId: String,
        userId: String,
        comName: String? = null,
        comUrl: String? = null,
        apiKey: String? = null
    ): CompanyInfoEntity? {
        val existing = dao.getById(comId) ?: return null
        // 如果是本地运营商，不更新 api_key
        val isLocal = existing.comName == "本地"

        val finalApiKey = when {
            isLocal -> SecureStorage.getApiKey(comId) ?: ""
            apiKey != null && !apiKey.contains("****") -> {
                // 真实 Key（非掩码）→ 加密存储
                SecureStorage.storeApiKey(comId, apiKey)
                apiKey
            }
            apiKey != null && apiKey.contains("****") -> {
                // 掩码值 → 不覆盖，保留原有 Key
                SecureStorage.getApiKey(comId) ?: ""
            }
            else -> SecureStorage.getApiKey(comId) ?: ""
        }

        // DB 中只存标记
        val dbApiKey = if (finalApiKey.isNotBlank()) "SECURE" else ""
        val newEntity = existing.copy(
            comName = comName ?: existing.comName,
            comUrl = comUrl ?: existing.comUrl,
            apiKey = dbApiKey,
            updatedAt = System.currentTimeMillis()
        )
        dao.update(newEntity)

        // 如果运营商名称变更，同步更新关联模型
        if (comName != null && comName != existing.comName) {
            aiModelRepo?.updateAllCompanyName(userId, comId, comName)
        }
        return newEntity.copy(apiKey = finalApiKey)  // 返回时注入真实 Key
    }

    /**
     * 删除运营商，并删除关联的所有模型 + 清除 SecureStorage 中的 API Key
     */
    suspend fun deleteCompany(comId: String, userId: String? = null): Boolean {
        val company = dao.getById(comId) ?: return false
        // 可选检查 userId 权限
        if (userId != null && company.userId != userId) {
            return false
        }
        // 关联模型与主行同事务删除：中途失败整体回滚，
        // 不会出现"模型配置已删而运营商行还在"的半删状态
        var companyDeleted = false
        val deleteAll: suspend () -> Unit = {
            aiModelRepo?.deleteByCompanyId(comId, userId)
            companyDeleted = dao.deleteById(comId) > 0
        }
        if (db != null) db.withTransaction { deleteAll() } else deleteAll()
        // SecureStorage 非 DB 资源，事务提交后再清理（失败仅残留孤儿 Key，不破坏 DB 一致性）
        SecureStorage.deleteApiKey(comId)
        return companyDeleted
    }

    /**
     * 保存或更新（整合逻辑）
     * 返回结果描述
     */
    suspend fun saveOrUpdate(
        comId: String?,
        userId: String,
        comName: String,
        comUrl: String,
        apiKey: String?
    ): Pair<CompanyInfoEntity, Boolean> { // true: 新增, false: 更新
        if (comId.isNullOrBlank()) {
            val newEntity = createCompany(userId, comName, comUrl, apiKey ?: "")
            return newEntity to true
        } else {
            // 检查是否已存在
            val existing = dao.getById(comId)
            if (existing == null) {
                // 指定ID但不存在，创建
                val newEntity = createCompany(userId, comName, comUrl, apiKey ?: "", comId)
                return newEntity to true
            } else {
                val updated = updateCompany(comId, userId, comName, comUrl, apiKey)
                return updated!! to false
            }
        }
    }

    suspend fun countByUserId(userId: String) = dao.countByUserId(userId)

    suspend fun checkExists(comId: String, userId: String? = null) = dao.checkExists(comId, userId)

    /**
     * 掩码 API Key（仅用于显示，不修改数据库）
     */
    fun maskApiKey(company: CompanyInfoEntity): CompanyInfoEntity {
        val key = company.apiKey
        val masked = when {
            key.length > 4 -> "****" + key.takeLast(4)
            key.isNotEmpty() -> "****"
            else -> key
        }
        return company.copy(apiKey = masked)
    }

    suspend fun maskApiKeys(companies: List<CompanyInfoEntity>): List<CompanyInfoEntity> {
        return companies.map { maskApiKey(it) }
    }
}