// network/llm/LlmConfigResolver.kt
package com.ai.stargglechat.network.llm

import com.ai.stargglechat.config.SwitchConfig
import com.ai.stargglechat.data.local.AppDatabase
import com.ai.stargglechat.data.local.entity.AiModelInfoEntity
import com.ai.stargglechat.data.repository.AiModelInfoRepository
import com.ai.stargglechat.data.repository.AiPurposeModelRepository
import com.ai.stargglechat.data.repository.CompanyInfoRepository
import com.ai.stargglechat.data.repository.UserInfoRepository

/**
 * 本地模型配置解析器。
 *
 * 真源：
 * - 启用的文本模型：[AiModelInfoRepository.getActiveModel]（is_using='1' AND ai_model_type='0'）
 * - 启用的语音模型：[AiModelInfoRepository.getActiveTtsModel]（ai_model_type='2'）
 * - 运营商地址与 API Key：[CompanyInfoRepository.getById]（Key 已从 SecureStorage 解出）
 *
 * 解析失败一律抛 [NoActiveModelException]，不做云端静默回落——单机版必须让用户
 * 明确知道要先去「模型管理」配置模型。
 *
 * online 开关打开时（[SwitchConfig.isOnlineMode]，测试可经 [onlineMode] 注入覆盖）：
 * 不查本地模型表，直接返回 [StarggleGateway.endpoint]（网关按 purpose 头选模型）。
 * 语音 [resolveVoice] 不在网关范围，永远走本地配置。
 */
class LlmConfigResolver(
    private val aiModelRepo: AiModelInfoRepository,
    private val companyRepo: CompanyInfoRepository,
    private val userInfoRepo: UserInfoRepository? = null,
    private val purposeModelRepo: AiPurposeModelRepository? = null,
    private val onlineMode: () -> Boolean = { SwitchConfig.isOnlineMode }
) {
    constructor(db: AppDatabase) : this(
        AiModelInfoRepository(db.aiModelInfoDao()),
        CompanyInfoRepository(db.companyInfoDao()),
        UserInfoRepository(db.userInfoDao()),
        AiPurposeModelRepository(db.aiPurposeModelDao())
    )

    /**
     * 解析文本模型。
     *
     * @param purpose 分路键（"main" / async1..async15）；命中绑定时优先用绑定模型，
     *                绑定缺失或目标失效时静默回落 is_using=1 的文本模型。
     *                null = 不做分路（聊天等非冒险调用保持原有行为）。
     */
    suspend fun resolveText(userId: String, purpose: String? = null): LlmEndpoint {
        if (userId.isBlank()) throw NoActiveModelException("用户信息为空，无法解析模型配置")
        if (onlineMode()) return gatewayEndpoint(userId)
        val model = resolveBoundModel(userId, purpose)
            ?: aiModelRepo.getActiveModel(userId)
            ?: throw NoActiveModelException("未配置文本模型，请到 用户 → 模型管理 启用一个模型")
        return buildEndpoint(model)
    }

    /** online 模式：网关按 X-Starggle-Purpose 头选模型，endpoint 只需身份与思考偏好。 */
    private suspend fun gatewayEndpoint(userId: String): LlmEndpoint =
        StarggleGateway.endpoint(userId, isThink = gatewayThink(userId))

    /** 思考偏好仍取 user_info.is_think；无用户行/未配置 = 非思考。 */
    private suspend fun gatewayThink(userId: String): Boolean =
        userInfoRepo?.getByUserId(userId)?.isThink == 1

    /**
     * purpose 绑定解析：命中且目标模型仍是该用户的文本模型才采用。
     *
     * 以下情况一律返回 null，由 [resolveText] 回落 active model：
     * - 未配置分路存储（旧构造路径/单测）
     * - purpose 为空或没有绑定
     * - 绑定指向的模型已被删除
     * - 绑定指向 TTS 模型，或模型不属于该用户
     *
     * 残留绑定不主动删除：用户把模型加回来即自动恢复，无需重新配置。
     */
    private suspend fun resolveBoundModel(userId: String, purpose: String?): AiModelInfoEntity? {
        if (purpose.isNullOrBlank()) return null
        val repo = purposeModelRepo ?: return null
        val binding = repo.getBinding(userId, purpose) ?: return null
        val model = aiModelRepo.getById(binding.aiModelId) ?: return null
        return model.takeIf { it.userId == userId && it.aiModelType == TEXT_MODEL_TYPE }
    }

    /** 语音模型；未配置返回 null，由 TTS 层决定错误提示或 Edge 兜底。 */
    suspend fun resolveVoice(userId: String): LlmEndpoint? {
        if (userId.isBlank()) return null
        val model = aiModelRepo.getActiveTtsModel(userId) ?: return null
        return buildEndpoint(model, allowMissingCompany = true)
    }

    private suspend fun buildEndpoint(
        model: AiModelInfoEntity,
        allowMissingCompany: Boolean = false
    ): LlmEndpoint {
        // Edge 语音由本地/公共接口合成，不需要 company_info 行
        if (model.comId == EDGE_TTS_ID) {
            return LlmEndpoint(
                userId = model.userId,
                modelId = model.aiModelId,
                comId = model.comId,
                comName = model.comName.ifBlank { "Edge" },
                modelName = model.aiModelName,
                baseUrl = "",
                apiKey = "",
                isThink = false,
                isStream = false,
                provider = com.ai.stargglechat.network.service.CallModelStreamService.Provider.OPENAI_COMPAT,
                extraConfig = model.extraConfig
            )
        }

        val company = companyRepo.getById(model.comId)
        val baseUrl = company?.comUrl?.trim().orEmpty()
        if (company == null || baseUrl.isBlank()) {
            if (allowMissingCompany) return emptyVoiceEndpoint(model)
            throw NoActiveModelException(
                "模型「${model.aiModelName}」对应的运营商未配置请求地址，请到 运营商管理 补全"
            )
        }

        // 思考开关的用户入口仍是 user_info.is_think（聊天/房间页的「深度思考」）；
        // 模型行 is_think 仅作为没有用户偏好时的默认值。
        val userThink = userInfoRepo?.getByUserId(model.userId)?.isThink
        return LlmEndpoint(
            userId = model.userId,
            modelId = model.aiModelId,
            comId = model.comId,
            comName = company.comName,
            modelName = model.aiModelName,
            baseUrl = baseUrl,
            apiKey = company.apiKey,
            isThink = if (userThink != null) userThink == 1 else model.isThink == "1",
            isStream = model.isStream != "0",
            provider = LlmProviderAdapter.detect(model.aiModelName, baseUrl),
            extraConfig = model.extraConfig
        )
    }

    private fun emptyVoiceEndpoint(model: AiModelInfoEntity) = LlmEndpoint(
        userId = model.userId,
        modelId = model.aiModelId,
        comId = model.comId,
        comName = model.comName,
        modelName = model.aiModelName,
        baseUrl = "",
        apiKey = "",
        isThink = false,
        isStream = false,
        provider = com.ai.stargglechat.network.service.CallModelStreamService.Provider.OPENAI_COMPAT,
        extraConfig = model.extraConfig
    )

    companion object {
        const val EDGE_TTS_ID = "edge_tts"

        /** ai_model_info.ai_model_type 的文本模型取值（与 getActiveModel 查询条件一致）。 */
        private const val TEXT_MODEL_TYPE = "0"
    }
}
