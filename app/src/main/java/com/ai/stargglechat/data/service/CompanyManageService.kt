// services/CompanyManageService.kt
package com.ai.stargglechat.services

import kotlinx.coroutines.CancellationException
import com.ai.stargglechat.data.util.SnowflakeIdGenerator
import com.ai.stargglechat.config.AppLogger
import com.ai.stargglechat.data.local.entity.CompanyInfoEntity
import com.ai.stargglechat.data.repository.AiModelInfoRepository
import com.ai.stargglechat.data.repository.CompanyInfoRepository
import com.ai.stargglechat.data.util.DataTool

class CompanyManageService(
    private val companyRepository: CompanyInfoRepository,
    private val aiModelRepository: AiModelInfoRepository
) {
    private val snowflakeIdGenerator = SnowflakeIdGenerator(datacenterId = 0, workerId = 0)
    companion object {
        private const val TAG = "CompanyManageService"
        private const val LOCAL_COMPANY = "本地"
        private const val DEFAULT_COMPANY_NAME = "OpenAI 兼容（自定义）"
        private const val DEFAULT_COMPANY_URL = "https://api.openai.com/v1"
    }

    // ==================== 获取用户运营商列表（已掩码） ====================
    /**
     * 获取用户运营商列表（已掩码 API Key）
     * 对应 Python: POST /company/list
     */
    suspend fun getCompanyList(userId: String): Result<List<CompanyInfoEntity>> = runCatching {
        val companies = companyRepository.getByUserId(userId)
        companies.map { companyRepository.maskApiKey(it) }
    }.onFailure { e ->
        if (e is CancellationException) throw e
        AppLogger.e(TAG, "获取运营商列表失败: userId=$userId", e)
    }

    // ==================== 保存或更新运营商 ====================
    /**
     * 保存或更新运营商（统一入口）
     * 对应 Python: POST /company/save-or-update
     */
    suspend fun saveOrUpdateCompany(
        userId: String,
        comId: String?,
        comName: String,
        comUrl: String,
        apiKey: String
    ): Result<CompanyInfoEntity> = runCatching {
        if (comId.isNullOrBlank()) {
            // 新增
            val newId = snowflakeIdGenerator.nextIdString()
            val entity = companyRepository.createCompany(userId, comName, comUrl, apiKey, newId)
            companyRepository.getById(newId) ?: throw Exception("运营商创建后获取失败")
        } else {
            // 更新
            val existing = companyRepository.getById(comId)
                ?: throw NoSuchElementException("运营商不存在")
            if (existing.userId != userId) throw SecurityException("无权修改该运营商")

            var finalApiKey = apiKey
            if (existing.comName == LOCAL_COMPANY) {
                finalApiKey = existing.apiKey
            } else if (apiKey.contains("****") && existing.apiKey.isNotBlank()) {
                finalApiKey = existing.apiKey
            }
            companyRepository.updateCompany(comId, userId, comName, comUrl, finalApiKey)
            companyRepository.getById(comId)
                ?: throw Exception("运营商更新后获取失败")
        }
    }.onFailure { e ->
        if (e is CancellationException) throw e
        AppLogger.e(TAG, "保存或更新运营商失败: userId=$userId, comId=$comId", e)
    }

    // ==================== 删除运营商 ====================
    /**
     * 删除运营商及其关联模型
     * 对应 Python: POST /company/delete
     */
    suspend fun deleteCompany(userId: String, comId: String): Result<Boolean> = runCatching {
        val company = companyRepository.getById(comId)
            ?: throw NoSuchElementException("运营商不存在")
        if (company.userId != userId) throw SecurityException("无权删除该运营商")

        // 关联模型由 companyRepository.deleteCompany 在同事务内级联删除，
        // 不在此处事务外预删，避免"模型已删而运营商回滚保留"的半删状态
        val deleted = companyRepository.deleteCompany(comId, userId)
        if (!deleted) throw Exception("运营商删除失败")
        true
    }.onFailure { e ->
        if (e is CancellationException) throw e
        AppLogger.e(TAG, "删除运营商失败: userId=$userId, comId=$comId", e)
    }

    // ==================== 根据 ID 获取单个运营商（已掩码） ====================
    /**
     * 根据运营商 ID 获取信息（API Key 已掩码）
     * 对应 Python: GET /company/{com_id}
     */
    suspend fun getCompanyById(comId: String): Result<CompanyInfoEntity> = runCatching {
        val company = companyRepository.getById(comId)
            ?: throw NoSuchElementException("运营商不存在")
        companyRepository.maskApiKey(company)
    }.onFailure { e ->
        if (e is CancellationException) throw e
        AppLogger.e(TAG, "获取运营商详情失败: comId=$comId", e)
    }

    // ==================== 根据用户 ID 获取运营商列表 ====================
    /**
     * 根据加密的用户 ID 获取运营商列表（已掩码）
     * 对应 Python: GET /company/user/{user_id}
     */
    suspend fun getCompaniesByUserId(userId: String): Result<List<CompanyInfoEntity>> = runCatching {
        if (userId.isBlank()) throw IllegalArgumentException("用户ID无效")
        val companies = companyRepository.getByUserId(userId)
        companies.map { companyRepository.maskApiKey(it) }
    }.onFailure { e ->
        if (e is CancellationException) throw e
        AppLogger.e(TAG, "根据用户ID获取运营商列表失败: userIdEnc=$userId", e)
    }

    // ==================== 验证运营商 API Key 有效性 ====================
    /**
     * 验证运营商 API Key 是否有效（非本地、非空且长度大于6）
     * 对应 Python: POST /company/validate-api-key
     */
    suspend fun validateApiKey(comId: String): Result<Map<String, Any?>> = runCatching {
        val company = companyRepository.getById(comId)
            ?: throw NoSuchElementException("运营商不存在")

        val isValid = if (company.comName == LOCAL_COMPANY) {
            true
        } else {
            company.apiKey.length > 6
        }
        val map = mapOf(
            "com_id" to comId,
            "valid" to isValid,
            "type" to if (company.comName == LOCAL_COMPANY) "local" else "remote"
        )
        DataTool.toCamelKeys(map) as Map<String, Any?>
    }.onFailure { e ->
        if (e is CancellationException) throw e
        AppLogger.e(TAG, "验证API Key失败: comId=$comId", e)
    }

    // ==================== 搜索运营商（分页） ====================
    /**
     * 搜索运营商，支持按名称模糊匹配及用户ID筛选
     * 对应 Python: GET /company/?com_name=...&user_id=...&skip=...&limit=...
     * @param userIdEnc 加密的用户ID（可选）
     * @param comName 运营商名称关键词（可选）
     * @param limit 每页条数
     * @param offset 偏移量
     * @return Pair<List<CompanyInfoEntity>, Int> 列表及总条数
     */
    suspend fun searchCompanies(
        userId: String? = null,
        comName: String? = null,
        limit: Int = 100,
        offset: Int = 0
    ): Result<Pair<List<CompanyInfoEntity>, Int>> = runCatching {
        val (companies, total) = companyRepository.search(userId, comName, limit, offset)
        companies.map { companyRepository.maskApiKey(it) } to total
    }.onFailure { e ->
        if (e is CancellationException) throw e
        AppLogger.e(TAG, "搜索运营商失败: userIdEnc=$userId, comName=$comName", e)
    }

    // ==================== 掩码测试（可选，对齐 mask-test 接口） ====================
    /**
     * 测试 API Key 掩码功能，创建临时记录并返回掩码对比
     * 对应 Python: POST /company/mask-test
     */
    suspend fun testApiKeyMasking(
        comName: String,
        comUrl: String,
        apiKey: String,
        userId: String
    ): Result<Map<String, Any?>> = runCatching {
        val testComId = snowflakeIdGenerator.nextIdString()
        // 创建临时测试记录
        val entity = companyRepository.createCompany(userId, comName, comUrl, apiKey, testComId)
        // 重新获取并掩码
        val fetched = companyRepository.getById(testComId)
        if (fetched != null) {
            val masked = companyRepository.maskApiKey(fetched)
            // 清理测试数据
            companyRepository.deleteCompany(testComId, userId)
            val map = mapOf(
                "original_api_key" to apiKey,
                "masked_api_key" to masked.apiKey,
                "test_id" to testComId
            )
            DataTool.toCamelKeys(map) as Map<String, Any?>
        } else {
            throw Exception("测试记录创建失败")
        }
    }.onFailure { e ->
        if (e is CancellationException) throw e
        AppLogger.e(TAG, "API Key 掩码测试失败: userIdEnc=$userId", e)
    }

    // ==================== 辅助：更新运营商名称（调用方一般通过 AiModelInfoService） ====================
    /**
     * 当运营商名称变更时，更新关联的所有 AI 模型中的运营商名称
     * 注意：原 Python 中该逻辑在 ai_model_info_controller 的 update-company-name 中，
     *       此处仅为 Service 层便捷方法。
     */
    suspend fun updateCompanyNameInModels(userId: String, comId: String, newComName: String): Int {
        // 实际调用 AiModelInfoService 中的 updateAllCompanyName
        // 为了避免循环依赖，这里简单示意；若需跨服务调用，请在 ViewModel 层组合
        AppLogger.w(TAG, "updateCompanyNameInModels 应由 AiModelInfoService 实现，此处仅作占位")
        return 0
    }

    // ==================== 单机版默认运营商 ====================
    /**
     * 首次使用时保证至少有一个运营商可选。
     * 单机版只建一条中性 OpenAI 兼容记录，用户自行改成自己的服务商与 Key；
     * 不预置旧版 13 条空 Key 运营商（对本地单机场景只是噪音）。
     *
     * @return 是否新建了默认运营商
     */
    suspend fun ensureDefaultCompanies(userId: String): Boolean = runCatching {
        if (userId.isBlank()) return false
        if (companyRepository.countByUserId(userId) > 0) return false
        companyRepository.createCompany(
            userId = userId,
            comName = DEFAULT_COMPANY_NAME,
            comUrl = DEFAULT_COMPANY_URL,
            apiKey = ""
        )
        true
    }.getOrElse { e ->
        if (e is CancellationException) throw e
        AppLogger.e(TAG, "初始化默认运营商失败: userId=$userId", e)
        false
    }
}