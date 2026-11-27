// services/tts/TTSManager.kt
package com.ai.stargglechat.services.tts

import AliyunTTSService
import EdgeTTSService
import MiMoTTSService
import com.ai.stargglechat.data.util.SnowflakeIdGenerator
import com.ai.stargglechat.data.local.entity.TTSTaskEntity
import com.ai.stargglechat.data.repository.AiModelInfoRepository
import com.ai.stargglechat.data.repository.CompanyInfoRepository
import com.ai.stargglechat.data.repository.RoleCardRepository
import com.ai.stargglechat.data.repository.RoleTTSVoiceRepository
import com.ai.stargglechat.data.repository.TTSTaskRepository
import com.ai.stargglechat.data.repository.UserInfoRepository
import com.ai.stargglechat.network.service.tts.BaseTTSService
import java.security.MessageDigest

class TTSManager(
    private val taskRepo: TTSTaskRepository,
    private val voiceRepo: RoleTTSVoiceRepository,
    private val aiModelRepo: AiModelInfoRepository,
    private val companyRepo: CompanyInfoRepository,
    private val userRepo: UserInfoRepository,
    private val roleCardRepo: RoleCardRepository
) {
    private val snowflakeIdGenerator = SnowflakeIdGenerator(datacenterId = 0, workerId = 0)

    suspend fun synthesize(
        text: String,
        userId: String,
        roleId: String,
        messageId: String? = null,
        voiceIdInput: String? = null,
        providerInput: String? = null,
        speed: Double = 1.0,
        audioFormat: String = "mp3"
    ): Triple<ByteArray?, String, String> {

        if (userId.isEmpty()) return Triple(null, "", "Invalid user ID")

        // 0. 本地启用的语音模型（ai_model_type = "2"）；未配置时回落到免费 Edge
        val activeModel = aiModelRepo.getActiveTtsModel(userId)

        // 1. 确定音色和提供商
        var useVoiceId: String? = voiceIdInput
        var useProvider: String? = providerInput

        if (useVoiceId == null || useProvider == null) {
            val roleCard = roleCardRepo.getByRoleId(roleId)
            val voiceType = roleCard?.voiceType
            if (!voiceType.isNullOrBlank()) {
                useVoiceId = voiceType
                useProvider = activeModel?.comName ?: "edge"
            } else {
                val roleVoice = voiceRepo.getByRoleId(roleId)
                if (roleVoice != null) {
                    useVoiceId = roleVoice.voiceId
                    useProvider = activeModel?.comName ?: roleVoice.provider
                } else {
                    useVoiceId = "default"
                    useProvider = activeModel?.comName ?: "edge"
                }
            }
        }
        // 选择启用模型时，提供商以模型配置为准
        if (activeModel != null && activeModel.comName.isNotBlank()) {
            useProvider = activeModel.comName
        }

        // 标准提供商名称
        val providerKey = useProvider?.lowercase() ?: ""
        val normalizedProvider = when {
            providerKey.contains("mimo") || providerKey.contains("xiaomi") || providerKey.contains("小米") -> "mimo"
            providerKey.contains("edge") -> "edge"
            providerKey.contains("aliyun") || providerKey.contains("阿里") || providerKey.contains("alibaba") -> "aliyun"
            else -> "edge" // 未知提供商时使用免费 Edge，而不是拿空 Key 调 mimo
        }

        val configuredModelName = activeModel?.aiModelName?.takeIf { it.isNotBlank() }
        val defaultModelName = when (normalizedProvider) {
            "mimo" -> "mimo-v2-tts"
            "aliyun" -> "cosyvoice-v1"
            else -> ""
        }
        val ttsModelName = configuredModelName ?: defaultModelName

        // 2. 生成缓存哈希（纳入模型，切换语音模型后不再命中旧音频）
        val cacheKey = "$text|$normalizedProvider|${activeModel?.comId ?: ""}|$ttsModelName|$useVoiceId|$speed|$audioFormat"
        val hash = MessageDigest.getInstance("MD5").digest(cacheKey.toByteArray())
            .joinToString("") { "%02x".format(it) }

        // 3. 查找缓存任务（不加载 audio_data BLOB，避免 CursorWindow 溢出）
        val cached = taskRepo.getCachedTask(hash, userId)
        if (cached != null) {
            val audioData = taskRepo.getAudioData(cached.taskId)
            if (audioData != null) {
                return Triple(audioData, cached.taskId, "")
            }
        }

        // 4. 创建任务记录
        val taskId = snowflakeIdGenerator.nextIdString()
        val task = TTSTaskEntity(
            taskId = taskId,
            userId = userId,
            roleId = roleId,
            messageId = messageId,
            textHash = hash,
            textContent = text,
            voiceProvider = normalizedProvider,   // 使用标准化名称
            voiceId = useVoiceId ?: "default",
            audioFormat = audioFormat,
            status = "pending"
        )
        taskRepo.create(task)

        // 5. 判断是否为 Edge TTS，并获取对应的服务实例
        val isEdge = normalizedProvider == "edge"
        val companyApiKey: String? = if (isEdge) null else {
            activeModel?.let { companyRepo.getById(it.comId)?.apiKey } ?: ""
        }

        val service: BaseTTSService = when (normalizedProvider) {
            "mimo"   -> MiMoTTSService(companyApiKey!!)
            "aliyun" -> AliyunTTSService(companyApiKey!!)
            "edge"   -> EdgeTTSService()
            else     -> error("Unsupported TTS provider: $normalizedProvider")
        }

        // 6. 合成
        val (audioData, error) = service.synthesize(
            text = text,
            voiceId = useVoiceId ?: "default",
            config = mapOf(
                "model" to ttsModelName,
                "speed" to speed,
                "format" to audioFormat
            )
        )

        if (error.isNotEmpty()) {
            taskRepo.update(task.copy(status = "failed", errorMsg = error))
            return Triple(null, taskId, error)
        }

        // 7. 保存音频并更新任务
        val completedTask = task.copy(
            audioData = audioData,
            status = "completed",
            completedAt = System.currentTimeMillis()
        )
        taskRepo.update(completedTask)

        return Triple(audioData, taskId, "")
    }
}