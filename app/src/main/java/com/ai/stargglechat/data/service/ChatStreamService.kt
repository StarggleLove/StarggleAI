// data/service/ChatStreamService.kt
package com.ai.stargglechat.data.service

import com.ai.stargglechat.data.util.SnowflakeIdGenerator
import com.ai.stargglechat.config.AppLogger
import com.ai.stargglechat.data.local.entity.ChatSummaryInfoEntity
import com.ai.stargglechat.data.local.entity.RoleCardEntity
import com.ai.stargglechat.data.local.entity.RoleCardSceneEntity
import com.ai.stargglechat.data.local.entity.UserDialogueHistoryEntity
import com.ai.stargglechat.data.local.entity.UserInfoEntity
import com.ai.stargglechat.data.repository.AiSwitchRepository
import com.ai.stargglechat.data.repository.ChatSummaryInfoRepository
import com.ai.stargglechat.data.repository.EmotionVectorInfoRepository
import com.ai.stargglechat.data.repository.RoleCardRepository
import com.ai.stargglechat.data.repository.RoleCardSceneRepository
import com.ai.stargglechat.data.repository.UserDialogueHistoryRepository
import com.ai.stargglechat.data.repository.UserDialogueHistorySummaryRepository
import com.ai.stargglechat.data.repository.UserInfoRepository
import com.ai.stargglechat.data.util.DataTool
import com.ai.stargglechat.data.util.MessageVariants
import com.ai.stargglechat.data.util.PromptBuilder
import com.ai.stargglechat.network.llm.LlmConfigResolver
import com.ai.stargglechat.network.service.CallModelStreamService
import com.ai.stargglechat.network.service.DeepSeekService
import com.ai.stargglechat.services.RoleContentSummaryService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import com.ai.stargglechat.data.model.PromptDialogueHistory
import com.ai.stargglechat.data.util.DealJsonSchema
import com.ai.stargglechat.embedding.EmbeddingService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.GlobalScope
import kotlinx.coroutines.launch
import kotlin.text.isNullOrBlank

/** 单轮回复解析结果：正文与记忆摘要。 */
data class ParsedReplyChunk(
    val mainContent: String,
    val summaryContent: String
)

/**
 * 聊天流式服务（对应原 ai_reply_stream_controller.py 的复杂逻辑）
 * 注意本服务只针对chatScreen个人聊天1v1模式，禁止关联AIRoom
 */
class ChatStreamService(
    private val serviceScope: CoroutineScope,
    private val userInfoRepo: UserInfoRepository,
    private val roleCardRepo: RoleCardRepository,
    private val userDialogueHistoryRepo: UserDialogueHistoryRepository,
    private val userDialogueHistorySummaryRepo: UserDialogueHistorySummaryRepository,
    private val chatSummaryInfoRepo: ChatSummaryInfoRepository,
    private val aiSwitchRepo: AiSwitchRepository,
    private val deepSeekService: DeepSeekService,
    private val callModelStreamService: CallModelStreamService,
    private val llmConfigResolver: LlmConfigResolver,
    private val roleContentSummaryService: RoleContentSummaryService,
    private val roleCardSceneRepo: RoleCardSceneRepository,
    private val embeddingService: EmbeddingService,
    private val emotionVectorInfoRepo: EmotionVectorInfoRepository,
    private val lorebookService: LorebookService
) {

    // 雪花 ID 生成器（可根据需要调整数据中心 ID 和机器 ID）
    private val snowflakeIdGenerator = SnowflakeIdGenerator(datacenterId = 0, workerId = 0)

    companion object {
        private const val TAG = "ChatStreamService"

        // 清洗大模型回复
        fun dealOutMsg(outmsg: String, roleName: String): String {
            if (outmsg.isEmpty()) return outmsg
            var msg = outmsg
                .replace("<", "(") //返回内容固定场景动作心理等细节用中文括号
                .replace(">", ")")
                .replace("\"", "")
                .replace("我：", "")
                .replace("我:", "")
                .replace("“", "")
                .replace("”", "")
                .replace("「", "")
                .replace("」", "")
                .replace("$roleName：", "")
                .replace("$roleName:", "")
            val roleNameTrimmed = roleName.replace(" ", "")
            msg = msg.replace("$roleNameTrimmed：", "")
                .replace("$roleNameTrimmed:", "")
            // 只压空格/制表符，保留换行：多段回复不能被折成一行
            msg = Regex("[^\\S\\n]+").replace(msg, " ")
            msg = Regex("(\\d+)[)）]").replace(msg, "$1，")
            msg = Regex("([，。！？])\\1+").replace(msg, "$1")
            msg = Regex("([！？])([！？。，])+").replace(msg, "$1")
            msg = Regex("([。，])([！？。，])+").replace(msg, "$1")
            msg = Regex("^[，。！？]+").replace(msg, "")
            val endPattern = Regex("([，。！？]+)$")
            val endMatch = endPattern.find(msg)
            if (endMatch != null) {
                val endPunc = endMatch.value
                val optimized = when {
                    "！" in endPunc -> "！"
                    "？" in endPunc -> "？"
                    "。" in endPunc -> "。"
                    "，" in endPunc -> "，"
                    else -> endPunc.first().toString()
                }
                msg = endPattern.replace(msg, optimized)
            }
            return msg.trim()
        }

        // 简化的关键词提取（Android 端无 jieba）
        fun getCoreWords(userMessage: String): String {
            // 简单提取名词？或者返回空 JSON
            return """{"key":[]}"""
        }

        /**
         * 解析单轮回复增量。
         *
         * 单人聊天约定模型输出 JSON（main_content / summary_content），但第三方模型或网关
         * 未必遵守 JSON 模式；这里做宽松兜底，绝不让解析失败拖垮整次发送：
         * - 能截出完整 JSON 且 main_content 非空 → 取字段；
         * - 其余情况（纯文本、半截 JSON、JSON 缺 main_content）→ 整段当正文。
         */
        fun parseReplyChunk(raw: String): ParsedReplyChunk {
            val trimmed = raw.trim()
            val start = trimmed.indexOf('{')
            val end = trimmed.lastIndexOf('}')
            if (start >= 0 && end > start) {
                val map = DealJsonSchema.systemContentJsonToMap(trimmed.substring(start, end + 1))
                val main = map["main_content"].orEmpty()
                if (main.isNotBlank()) {
                    return ParsedReplyChunk(main, map["summary_content"].orEmpty())
                }
            }
            return ParsedReplyChunk(trimmed, "")
        }

        // 标记对话失败
        suspend fun markDialogueAsFailed(
            historyId: String,
            errorMessage: String,
            historyRepo: UserDialogueHistoryRepository
        ) {
            val history = historyRepo.getById(historyId) ?: return
            val formattedError = when {
                errorMessage.contains("Connection refused") ||
                        errorMessage.contains("localhost") ||
                        errorMessage.contains("连接失败") ||
                        errorMessage.contains("访问超时") ->
                    "连接失败或访问超时，请稍后重试！请检查运营商和模型配置参数！"
                errorMessage.contains("内容因违反政策") ||
                        errorMessage.contains("内容因外部原因") ->
                    "内容因外部原因获取失败，请检查内容是否符合第三方模型规范。"
                else -> errorMessage
            }
            historyRepo.update(
                history.copy(
                    isSuccess = "0",
                    systemDialogue = formattedError,
                    dialogueTime = System.currentTimeMillis()
                )
            )
        }
    }

    // ==================== 发送前预处理 ====================
    suspend fun prepareMessage(
        userId: String,
        roleId: String,
        sceneId: String,
        userMessage: String
    ): String {
        // 检查角色存在
        val role = roleCardRepo.getByRoleId(roleId)
            ?: throw NoSuchElementException("角色不存在")

        return dealSendMsgPre(userId, roleId, sceneId, userMessage, "")
    }

    private suspend fun dealSendMsgPre(
        userId: String,
        roleId: String,
        sceneId: String,
        userMessage: String,
        refiningDialogue: String
    ): String {
        // 查找最近失败的对话，如果消息相同则复用历史ID
        val recentFailed = userDialogueHistoryRepo.getRecentFailedDialogue(roleId, userId, sceneId)
        if (recentFailed != null && userMessage == recentFailed.userDialogue) {
            return recentFailed.historyId
        }
        // 使用雪花算法生成唯一ID
        val historyId = snowflakeIdGenerator.nextIdString()
        val entity = UserDialogueHistoryEntity(
            historyId = historyId,
            roleId = roleId,
            userId = userId,
            sceneId = sceneId,
            userDialogue = userMessage,
            isSuccess = "0",
            isRefined = "0",
            isRefinedSummary = "0",
            isSensitive = 0,
            refiningDialogue = refiningDialogue.ifEmpty { null }
        )
        userDialogueHistoryRepo.create(entity)
        return historyId
    }

    // ==================== 流式发送消息（改造后，自动后处理） ====================
    fun sendMessageStream(
        userMessage: String,
        historyId: String,
        userId: String,
        roleId: String,
        sceneId: String
    ): Flow<String> = flow {

        val roleCard = roleCardRepo.getByRoleId(roleId)
            ?: run {
                AppLogger.e(TAG, "角色不存在: roleId=$roleId")
                emit("error: 角色不存在")
                return@flow
            }

        val endpoint = llmConfigResolver.resolveText(userId)

        val sendMap = buildSendMap(
            historyId = historyId,
            userMessage = userMessage,
            userId = userId,
            roleId = roleId,
            sceneId = sceneId,
            roleCard = roleCard,
            modelName = endpoint.modelName
        )

        // 累积完整回复
        val fullReplyBuilder = StringBuilder()
        val userContent = sendMap["SendMsg"] as? String ?: ""
        var summaryContent = ""
        callModelStreamService.getModelResponseStream(
            systemContent = sendMap["SysSetting"] as? String ?: "",
            userContent = userContent,
            length = (sendMap["replyLengthEnd"] as? String)?.toIntOrNull() ?: 300,
            endpoint = endpoint,
            inparamSys = sendMap
        ).collect { chunk ->
//            if (chunk.isNullOrBlank() || chunk == "null") return@collect
//            if (chunk in listOf("「", "」", "「", "」")) return@collect
//            val cleaned = chunk.replace("\r", "").replace("\n", "")
//            fullReplyBuilder.append(cleaned)
//            emit(cleaned)
            if (!chunk.isNullOrBlank() && chunk != "null") {
                if (chunk.startsWith("错误:") || chunk.startsWith("SystemError,")) {
                    throw Exception(chunk)
                }

                AppLogger.d("完整返回报文：", chunk)
                val parsed = parseReplyChunk(chunk)
                if (parsed.mainContent.isBlank()) {
                    throw Exception("获取大模型返回信息失败")
                }
                emit(parsed.mainContent)
                fullReplyBuilder.append(parsed.mainContent)
                if (parsed.summaryContent.isNotBlank()) {
                    summaryContent = parsed.summaryContent
                }
            }
        }

        // 流结束后，自动执行后处理（更新历史记录、触发总结等）
        handleReply(sendMap, fullReplyBuilder.toString(), summaryContent)
    }.flowOn(Dispatchers.IO)

    // ==================== 流式重新生成（改造后，自动后处理） ====================
    fun regenerateStream(
        historyId: String,
        userId: String,
        roleId: String,
        sceneId: String
    ): Flow<String> = flow {

        val history = userDialogueHistoryRepo.getById(historyId)
            ?: throw NoSuchElementException("历史记录不存在")

        val roleCard = roleCardRepo.getByRoleId(roleId)
            ?: throw NoSuchElementException("角色不存在")

        val endpoint = llmConfigResolver.resolveText(userId)

        val userMessage = history.userDialogue
            ?: throw IllegalStateException("用户消息为空，无法重新生成")

        val sendMap = buildSendMap(
            historyId = historyId,
            userMessage = userMessage,
            userId = userId,
            roleId = roleId,
            sceneId = sceneId,
            roleCard = roleCard,
            refiningDialogue = history.refiningDialogue,
            outRecentMsg = history.dialogueKeywords,
            modelName = endpoint.modelName
        )

        val fullReplyBuilder = StringBuilder()
        var summaryContent =""
        callModelStreamService.getModelResponseStream(
            systemContent = sendMap["SysSetting"] as? String ?: "",
            userContent = sendMap["SendMsg"] as? String ?: "",
            length = (sendMap["replyLengthEnd"] as? String)?.toIntOrNull() ?: 300,
            endpoint = endpoint,
            inparamSys = sendMap
        ).collect { chunk ->
//            if (chunk.isNullOrBlank() || chunk == "null") return@collect
//            if (chunk in listOf("「", "」", "「", "」")) return@collect
//            val cleaned = chunk.replace("\r", "").replace("\n", "")
//            fullReplyBuilder.append(cleaned)
//            emit(cleaned)
            if (!chunk.isNullOrBlank() && chunk != "null") {
                if (chunk.startsWith("错误:") || chunk.startsWith("SystemError,")) {
                    throw Exception(chunk)
                }

                AppLogger.d("完整返回报文：", chunk)
                val parsed = parseReplyChunk(chunk)
                if (parsed.mainContent.isBlank()) {
                    throw Exception("获取大模型返回信息失败")
                }
                emit(parsed.mainContent)
                fullReplyBuilder.append(parsed.mainContent)
                if (parsed.summaryContent.isNotBlank()) {
                    summaryContent = parsed.summaryContent
                }
            }
        }

        // 流结束后自动后处理（重回路径：新回复作为新候选追加）
        handleReply(sendMap, fullReplyBuilder.toString(), summaryContent, isRegenerate = true)
    }.flowOn(Dispatchers.IO)

    /**
     * 构建发送给模型的完整参数映射
     * 扩展为支持重新生成时的 refiningDialogue 和 outRecentMsg
     * ========== 修改点：根据 sceneId 读取场景卡，覆盖 roleCard 的对应字段 ==========
     */
    private suspend fun buildSendMap(
        historyId: String,
        userMessage: String,
        userId: String,
        roleId: String,
        sceneId: String,
        roleCard: RoleCardEntity,
        refiningDialogue: String? = null,
        outRecentMsg: String? = null,
        modelName: String = ""
    ): MutableMap<String, Any?> {
        val history = userDialogueHistoryRepo.getById(historyId)
            ?: throw NoSuchElementException("历史记录不存在")

        // 如果提供了 outRecentMsg（对话关键词），则更新当前历史记录的关键词字段
        if (!outRecentMsg.isNullOrBlank()) {
            userDialogueHistoryRepo.update(
                history.copy(dialogueKeywords = outRecentMsg)
            )
        }

        // 获取用户信息
        val userInfo = userInfoRepo.getByUserId(userId)
            ?: throw NoSuchElementException("用户不存在")

        // ========== 新增：查询场景卡，合并字段 ==========
        val sceneCard = roleCardSceneRepo.getSceneById(sceneId)
            ?: throw IllegalStateException("当前场景不存在，请返回后重新进入聊天")
        // 使用场景卡的值，缺失时回退到角色卡
        val effectiveDialogueScene = sceneCard.dialogueScene ?: roleCard.dialogueScene
        val effectiveUserPerception = sceneCard.userPerception ?: roleCard.userPerception
        val effectiveSpecialContentSupplement = sceneCard.specialContentSupplement ?: roleCard.specialContentSupplement

        // 处理强制指令
        var compulsory = userInfo.compulsorySettings ?: ""
        if (compulsory.isNotBlank()) {
            compulsory = compulsory
                .replace("{{user}}", userInfo.userName)
                .replace("{{char}}", roleCard.roleName)
        }

        // 获取最近对话（10条成功记录）
        val recentDialogues = userDialogueHistoryRepo.getRecentDialogues(
            roleId = roleId,
            userId = userId,
            sceneId = sceneId,
            limit = 10,
            isSuccess = "1"
        )

        // 检查总结标志
        var summaryFlag = true
        val summaryInfo = chatSummaryInfoRepo.getChatSummaryFlag(roleId, userId, sceneId)
        if (summaryInfo != null) {
            when (summaryInfo.refinedFlag) {
                "2" -> summaryFlag = false
                "0" -> {
                    summaryFlag = false
                    // 触发失败重试
                    roleContentSummaryService.checkAndRetryFailedSummary(
                        roleId = roleId,
                        userId = userId,
                        sceneId = sceneId,
                        roleCard = roleCard
                    )
                }
            }
        }

        // 深层记忆开关
        var userDeepSummaryMsg = ""
//        val deepSwitch = aiSwitchRepo.getValueById("90001", "1")
//        if (deepSwitch == "0") {
//            val outDeepMsg = history.dialogueKeywords ?: ""
//            val keywords = if (outDeepMsg.isBlank()) {
//                val core = getCoreWords(userMessage)
//                userDialogueHistoryRepo.update(
//                    history.copy(dialogueKeywords = core)
//                )
//                core
//            } else {
//                outDeepMsg
//            }
//            if (keywords.isNotBlank()) {
//                try {
//                    val keyList = org.json.JSONObject(keywords).optJSONArray("key") ?: org.json.JSONArray()
//                    val list = mutableListOf<String>()
//                    for (i in 0 until keyList.length()) list.add(keyList.getString(i))
//                    val summaries = userDialogueHistorySummaryRepo.getByKeywords(list)
//                    if (summaries.isNotEmpty()) {
//                        val param1 = buildString {
//                            append("历史久远记忆：\n")
//                            summaries.forEach { append(it.userRefiningDialogue) }
//                        }
//                        userDeepSummaryMsg = param1
//                    }
//                } catch (e: Exception) {
//                    AppLogger.w(TAG, "获取深层记忆失败", e)
//                }
//            }
//        }

        // 构建系统内容（使用）
//        val aiSystem = PromptBuilder.setAiData(
//            userName = userInfo.userName,
//            roleName = roleCard.roleName,
//            customContent = roleCard.customContent,
//            roleAge = roleCard.roleAge,
//            // ========== 使用场景卡的 specialContentSupplement ==========
//            specialContentSupplement = effectiveSpecialContentSupplement,
//            systemSettings = userInfo.systemSettings,
//            userBasicInfo = userInfo.userBasicInfo,
//            modelNames = listOf(modelList[0].aiModelName)
//        )

        // 角色记忆
        val roleMemoryParts = mutableListOf<String>()
        if (!effectiveUserPerception.isNullOrBlank()) {
            roleMemoryParts.add("$effectiveUserPerception")
        }
        var roleMem = roleMemoryParts.joinToString("\n")

        // ========== 新增：深度记忆检索 ==========
        val memoryChunk = recallDeepMemory(
            userMessage = userMessage,
            userId = userId,
            roleId = roleId,
            sceneId = sceneId
        )
        if (!memoryChunk.isNullOrBlank()) {
            roleMem += "\n\n【往事回忆】\n$memoryChunk"
        }

        // ========== 世界书召回（失败降级为空，不阻断聊天） ==========
        val lorebookScan = buildString {
            append(userMessage)
            recentDialogues.forEach {
                append("\n").append(it.userDialogue ?: "").append("\n").append(it.systemDialogue ?: "")
            }
        }.takeLast(LorebookMatcher.MAX_SCAN_TEXT_LENGTH)
        val lorebookBlock = try {
            lorebookService.matchAndBuild(listOf(roleId), userId, lorebookScan)
        } catch (e: Exception) {
            AppLogger.w(TAG, "世界书召回失败，跳过注入", e)
            ""
        }

        val aiSystem = PromptBuilder.setDarkCatData(
            userName = userInfo.userName,
            roleName = roleCard.roleName,
            modelName = modelName,
            customContent = roleCard.customContent,
            roleMemory=roleMem,
            // ========== 使用场景卡的 specialContentSupplement ==========
            specialContentSupplement = effectiveSpecialContentSupplement,
            worldSettingsStr = effectiveDialogueScene,
            userBasicInfo = userInfo.userBasicInfo,
            roleReplyLength = sceneCard.roleReplyLength,
            lorebookBlock = lorebookBlock.takeIf { it.isNotBlank() },
            personality = roleCard.personality,
            mesExample = roleCard.mesExample,
            postHistoryInstructions = roleCard.postHistoryInstructions
        )

        // 用户数据（历史对话）
        val userData = PromptBuilder.setUserData(
            userName = userInfo.userName,
            roleName = roleCard.roleName,
            roleId = roleCard.roleId,
            historyList = recentDialogues.map { dialogue ->
                PromptDialogueHistory(
                    userDialogue = dialogue.userDialogue,
                    systemDialogue = dialogue.systemDialogue,
                    isRefined = dialogue.isRefined
                )
            }
        )

        // 精炼检查
        val refinedResult = PromptBuilder.jlLastContent(
            userName = userInfo.userName,
            roleName = roleCard.roleName,
            userPerception = effectiveUserPerception,  // 使用场景值
            historyList = recentDialogues.map { dialogue ->
                PromptDialogueHistory(
                    userDialogue = dialogue.userDialogue,
                    systemDialogue = dialogue.systemDialogue,
                    isRefined = dialogue.isRefined
                )
            },
            summaryFlag = summaryFlag
        )

        // 组合系统定义
        var finalSystem = "$aiSystem\n"
        if (userDeepSummaryMsg.isNotEmpty()) {
            finalSystem += "\n$userDeepSummaryMsg"
        }

        // 用户消息处理
        var processedUserMsg = "${userInfo.userName}：$userMessage"
        processedUserMsg = DataTool.dealUserMessage(processedUserMsg,sceneCard.roleReplyLength)

        // ------------ 情绪增强拼接 ------------
//        processedUserMsg +="\n\n预判${roleCard.roleName}的情绪表现或合理的情绪变化、说话语气、动作表现或合理的动作变化、合理的场景物体变化\n"
//        val emotionEnhance = enhanceUserMessageWithEmotion(
//            userId = userId,
//            roleId = roleId,
//            sceneId = sceneId,
//            userMessage = userMessage,
//            roleCard = roleCard
//        )
//        if (!emotionEnhance.isNullOrBlank()) {
//            processedUserMsg += "\n\n${emotionEnhance}"
//        }
    // ------------------------------------

        // 单人聊天固定 ChatModel=1：JSON 输出 + 非流式整包解析，保证 main_content/summary_content 完整
        val chatModel = "1"

        // 在 buildSendMap() 末尾 return 之前加入
        val hisChatMaps: List<Map<String, String>> = userData.hisChat.map { dto ->
            mapOf(
                "user_dialogue" to (dto.userDialogue ?: ""),
                "system_dialogue" to (dto.systemDialogue ?: "")
            )
        }

        return mutableMapOf(
            "SysSetting" to finalSystem,
            "SendMsg" to processedUserMsg,
            "ChatModel" to chatModel,
            "historyMsg" to history,
            "HisChat" to hisChatMaps,
            "roleName" to roleCard.roleName,
            "historyId" to history.historyId,
            "replyLengthStart" to (userInfo.replyLengthStart ?: "1"),
            "replyLengthEnd" to (userInfo.replyLengthEnd ?: "300"),
            "roleId" to roleId,
            "userId" to userId,
            "userName" to userInfo.userName,
            "compulsorySettings" to compulsory,
            "old_user_content" to refinedResult.oldUserContent,
            "is_deal" to refinedResult.isDeal,
            "scene_id" to sceneId,
            // 重新生成时可能用到的额外字段，保留传递（非必须但利于调试）
            "refiningDialogue" to (refiningDialogue ?: ""),
            "outRecentMsg" to (outRecentMsg ?: "")
        )
    }

    // ==================== 处理大模型返回（背景任务） ====================
    suspend fun handleReply(
        sendMap: Map<String, Any?>,
        fullReply: String,
        summaryContent: String,
        isRegenerate: Boolean = false
    ) {
        val roleId = sendMap["roleId"] as? String ?: return
        val userId = sendMap["userId"] as? String ?: return
        val history = sendMap["historyMsg"] as? UserDialogueHistoryEntity ?: return
        val oldUserContent = sendMap["old_user_content"] as? String
        val isDeal = sendMap["is_deal"] as? String
        val sceneId = sendMap["scene_id"] as? String ?: ""
        val roleCard = roleCardRepo.getByRoleId(roleId) ?: return
        // 场景被删除时仍然要把回复落库，只是跳过依赖场景卡的记忆总结
        val roleCardScene = roleCardSceneRepo.getSceneById(sceneId)
        // 清除 <think> 标签
        var outmsg = fullReply.trim()
        outmsg = Regex("<think>.*?</think>", RegexOption.DOT_MATCHES_ALL).replace(outmsg, "")
        if (!(roleCard.roleName.contains("小说") || roleCard.roleName.contains("故事"))) {
            outmsg = dealOutMsg(outmsg, roleCard.roleName)
        }
        // deepseek 模型特殊清洗（云服务端路由，统一处理）
        outmsg = outmsg.replace("要不要", "").replace("突然", "").replace("无意识地", "")

        // 更新历史记录（重回路径：新回复作为新候选追加，旧候选保留可切回）
        val replyEntity = if (isRegenerate) MessageVariants.appendedWith(history, outmsg) else history
        userDialogueHistoryRepo.update(
            replyEntity.copy(
                systemDialogue = outmsg,
                isSuccess = "1",
                dialogueTime = System.currentTimeMillis()
            )
        )

        // 总结逻辑（场景卡缺失时跳过总结，但不影响回复落库）
        if (roleCardScene != null && !oldUserContent.isNullOrEmpty() && outmsg.isNotEmpty() &&
            (isDeal == "1" || isDeal == "2")
        ) {
            val deepSwitch = aiSwitchRepo.getValueById("90001", "1")
            val paramMap = mutableMapOf<String, Any?>(
                "scene_id" to sceneId,
                "90001" to deepSwitch
            )

            // ========== 修改点：传递 sceneId，以便总结服务更新场景卡 ==========
            val sysContent = if (isDeal == "1") {
                "你是一个文本分析器，使用${roleCard.roleName}的第一人称进行内容陈述总结，保留要点和细节作为角色记忆。"
            } else {
                "你是一个文本分析器，使用${roleCard.roleName}的第一人称对内容陈述总结进行更新，保留要点和细节作为角色记忆。"
            }
            val effectiveUserPerception = roleCardScene.userPerception ?: roleCard.userPerception
            val userContent = buildSummaryPrompt(roleCardScene, oldUserContent, isDeal, effectiveUserPerception)
            // 启动总结任务，现在会使用场景卡的信息进行更新
            roleContentSummaryService.startTask(
                roleCard = roleCard,
                hislist = listOf(history),
                sysContent = sysContent,
                userPerContent = userContent,
                userPerContentOri = oldUserContent,
                mode = "1",
                paramMap = paramMap,
                // 不需要额外传 sceneId，已经在 paramMap 中
            )
        }
        // ========== 新增：异步保存语义向量 ==========
        // 注意：这里使用 GlobalScope 启动协程，实际生产环境建议使用 ViewModelScope 或自定义 CoroutineScope
        // 在 handleReply 末尾
        serviceScope.launch(Dispatchers.IO) {
            try {
                saveDialogueEmbeddingVector(history.historyId, userId,summaryContent)
            } catch (e: Exception) {
                AppLogger.e(TAG, "保存语义向量失败: historyId=${history.historyId}", e)
            }
        }
    }

    // ========== 修改点：buildSummaryPrompt 仍然使用 roleCardScene.dialogueScene，但总结服务内部会处理场景卡更新 ==========
    private fun buildSummaryPrompt(roleCardScene: RoleCardSceneEntity, oldContent: String, isDeal: String?,
                                   effectiveUserPerception: String?): String {
        // 注意：这里暂时保留使用 roleCard.dialogueScene，因为总结时可能不需要区分场景初始描述，但如果需要可以进一步改造
        return if (isDeal == "1") {
            "历史对话记录如下：\n$oldContent\n原始场景描述如下：${roleCardScene.dialogueScene}\n"
        } else {
            "历史对话记录如下：【\n$oldContent】\n旧总结信息如下：【\n$effectiveUserPerception \n】\n"
        }
    }

    // ==================== 获取最新对话 ====================
    suspend fun getLatestDialogue(historyId: String): UserDialogueHistoryEntity? {
        return userDialogueHistoryRepo.getById(historyId)
    }

    // ==================== 重回预处理 ====================
    /**
     * 重回前的备份：重新生成失败/被停止时用来还原原回复，避免「旧回复已经删了、新回复也没来」。
     * ChatViewModel 是单实例串行使用，同一时刻只会有一条重回记录。
     */
    private var regenerateBackup: UserDialogueHistoryEntity? = null

    suspend fun regeneratePre(historyId: String, userId: String, roleId: String): String {
        val history = userDialogueHistoryRepo.getById(historyId)
            ?: throw NoSuchElementException("原消息不存在")
        // 先把当前回复快照进变体数组（换一个之后旧回复仍可切回）；
        // 备份取快照后的实体，失败还原时刚建立的变体不丢
        val snapshotted = MessageVariants.snapshotBeforeRegenerate(history)
        regenerateBackup = snapshotted
        userDialogueHistoryRepo.update(
            snapshotted.copy(
                refiningDialogue = null,
                isRefined = "0",
                isSuccess = "0",
                systemDialogue = null,
                dialogueTime = System.currentTimeMillis()
            )
        )
        return historyId
    }

    /** 重新生成失败或被停止时，把原回复写回。 */
    suspend fun restoreRegenerate(historyId: String) {
        val backup = regenerateBackup ?: return
        if (backup.historyId == historyId) {
            userDialogueHistoryRepo.update(backup)
            regenerateBackup = null
        }
    }

    /** 重新生成成功后丢弃备份。 */
    fun clearRegenerateBackup() {
        regenerateBackup = null
    }

    /**
     * 针对一条已完成的对话记录，计算并存储语义向量。
     * 规则：
     *  - 合并 userDialogue + systemDialogue 文本
     *  - 若总长度 > 150 字，先调用 DeepSeek 提取关键要素（≤100字），再 embedDocument
     *  - 若 ≤ 150 字，直接 embedDocument
     *  - 将向量转换为逗号分隔字符串存入 embedding_vector 字段
     */
    private suspend fun saveDialogueEmbeddingVector(
        historyId: String,
        userId: String,
        summaryContent : String
    ) {
        val record = userDialogueHistoryRepo.getById(historyId) ?: return
        val userText = record.userDialogue ?: ""
        val systemText = if (summaryContent != "") summaryContent else record.systemDialogue
        val combined = "用户：$userText。角色：$systemText"

        if (combined.length < 2) return

        // ---- 根据长度决定是否调用 DeepSeek 提取关键要素 ----
        val textForEmbedding = if (combined.length > 150) {
            val extractPrompt = "请从以下对话中提取最关键的要素，用于语义检索，输出一段不超过100字的摘要，直接输出，不加前缀。"
            val endpoint = llmConfigResolver.resolveText(userId)
            val response = deepSeekService.getModelResponse(
                systemContent = extractPrompt,
                userContent = combined,
                length = 100,
                endpoint = endpoint,
                hisChat = emptyList(),
                chatModel = "0",
                roleName = "",
                userName = "",
                compulsorySettings = "",
                isThinking = "0" //非思考模式
            )
            if (response.success && !response.content.isNullOrBlank()) {
                response.content.take(100)
            } else {
                AppLogger.w(TAG, "DeepSeek提取要素失败: ${response.errorMessage}，使用截断文本")
                combined.take(150)
            }
        } else {
            combined
        }

        // ---- 生成向量 ----
        val vector = try {
            embeddingService.embedDocument(textForEmbedding)
        } catch (e: Exception) {
            AppLogger.e(TAG, "Embedding 计算失败: historyId=$historyId", e)
            return
        }

        // ---- 存储 ----
        val vectorStr = vector.joinToString(",") { String.format("%.8f", it) }
        userDialogueHistoryRepo.update(record.copy(embeddingVector = vectorStr))
        AppLogger.d(TAG, "语义向量已存储: historyId=$historyId, 维度=${vector.size}")
    }

    /**
     * 深度记忆检索：
     *  1. 用户消息长度 ≤ 4 字则跳过
     *  2. 场景的 userPerception 不为空才启用
     *  3. 使用 embedQuery 将用户消息转为向量
     *  4. 暴力检索同一 scene 下所有已存储向量的历史对话
     *  5. 找到最高余弦相似度，若 > 0.65 则返回该对话文本作为“往事回忆”
     *
     * @return 匹配的对话文本，未匹配返回 null
     */
    private suspend fun recallDeepMemory(
        userMessage: String,
        userId: String,
        roleId: String,
        sceneId: String
    ): String? {
        if (userMessage.length <= 4) return null

        // 检查 userPerception 是否为空（仅当不为空表示可以进行深度检索）
        val sceneCard = roleCardSceneRepo.getSceneById(sceneId)
        val roleCard = roleCardRepo.getByRoleId(roleId) ?: return null
        val effectiveUserPerception = sceneCard?.userPerception ?: roleCard.userPerception
        if (effectiveUserPerception.isNullOrBlank()) return null

        // 1. 用户消息向量化
        val queryVector: FloatArray
        try {
            queryVector = embeddingService.embedQuery(userMessage)
        } catch (e: Exception) {
            AppLogger.e(TAG, "深度记忆检索：向量化用户消息失败", e)
            return null
        }

        // 2. 加载所有带向量的历史记录
        val records = userDialogueHistoryRepo.getAllWithEmbeddingVector(roleId, userId, sceneId)
        if (records.isEmpty()) return null

        // 3. 暴力匹配
        var bestSimilarity = -1f
        var bestRecord: UserDialogueHistoryEntity? = null

        for (record in records) {
            val vectorStr = record.embeddingVector ?: continue
            val vector = try {
                vectorStr.split(",").map { it.toFloat() }.toFloatArray()
            } catch (e: Exception) {
                continue
            }
            if (vector.size != EmbeddingService.EMBEDDING_DIM) continue  // 维度校验

            val similarity = embeddingService.cosineSimilarity(queryVector, vector)
            if (similarity > bestSimilarity) {
                bestSimilarity = similarity
                bestRecord = record
            }
        }

        if (bestRecord != null && bestSimilarity > 0.65f) {
            // 组装回忆文本
            val userPart = bestRecord.userDialogue?.let { "用户：$it" } ?: ""
            val sysPart = bestRecord.systemDialogue?.let { "角色：$it" } ?: ""
            return "$userPart $sysPart".trim()
        }

        return null
    }

    /**
     * 根据最近对话预判角色情绪，匹配情绪向量库，生成增强文本片段
     * @return 待拼接到用户消息末尾的文本，若无需增强则返回 null
     */
    private suspend fun enhanceUserMessageWithEmotion(
        userId: String,
        roleId: String,
        sceneId: String,
        userMessage: String,
        roleCard: RoleCardEntity
    ): String? {
        // 1. 获取开关（可选：从 ai_switch 表读取，例如 key = "emotion_enhance"）
        val enable = true // 实际可读取配置
        if (!enable) return null

        // 2. 获取最近成功的对话（按时间倒序，取前3轮）
        val recent = userDialogueHistoryRepo.getRecentDialogues(
            roleId = roleId,
            userId = userId,
            sceneId = sceneId,
            limit = 10,  // 多取一些，后面会裁剪
            isSuccess = "1"
        )
        if (recent.isEmpty()) return null

        // 3. 构造对话历史文本（格式：AI：xxx\n用户：xxx）
        val historyBuilder = StringBuilder()
        val items = mutableListOf<Pair<String, String>>() // (user, assistant)
        for (history in recent) {
            val user = history.userDialogue.orEmpty()
            val assistant = history.systemDialogue.orEmpty()
            if (user.isNotBlank() && assistant.isNotBlank()) {
                items.add(user to assistant)
            }
        }
        // 保留最新三轮（items 已按时间正序？getRecentDialogues 返回顺序取决于实现，一般按时间倒序，所以取最后3个）
        val lastThree = items.takeLast(3)
        for ((user, assistant) in lastThree) {
            historyBuilder.append("AI：${assistant}\n用户：${user}\n")
        }
        var historyText = historyBuilder.toString().trim()
        val finalUserMsg = userMessage

        // 4. 动态裁剪历史文本至不超过1000字符（保留完整对话轮次）
        fun trimHistory(history: String, maxLen: Int): String {
            if (history.length <= maxLen) return history
            // 按 "\n用户：" 分隔，保留最新完整轮次
            val parts = history.split("\n用户：")
            if (parts.size <= 1) return history.take(maxLen)
            var trimmed = ""
            for (i in parts.indices.reversed()) {
                val part = parts[i]
                val candidate = if (i == 0) part else "用户：$part"
                if ((trimmed.length + candidate.length + 2) <= maxLen) {
                    trimmed = if (trimmed.isEmpty()) candidate else "$candidate\n$trimmed"
                } else {
                    // 如果只剩最后一条 AI 消息且超长，截断 AI 消息到 500 字
                    if (trimmed.isEmpty() && candidate.startsWith("AI：")) {
                        trimmed = candidate.take(500)
                    }
                    break
                }
            }
            return trimmed.trim()
        }
        historyText = trimHistory(historyText, 1000)

        // 5. 调用 DeepSeek 预判情绪
        val systemPrompt = "你是一个交互设定分析系统，注意不是角色扮演要求。" +
                "你需要分析角色设定，历史对话记录，并结合用户最新消息，" +
                "预判并输出AI角色的内心戏、情绪表现或合理的情绪变化、说话语气、动作表现或合理的动作变化。"
        val userPrompt = """
        对话历史如下：
        $historyText
        
        用户最新消息：$finalUserMsg
        
        严格预判并输出${roleCard.roleName}下一次回复时最可能的内心戏、情绪表现或合理的情绪变化、说话语气、动作表现或合理的动作变化。
        """.trimIndent()

        val endpoint = llmConfigResolver.resolveText(userId)
        val response = deepSeekService.getModelResponse(
            systemContent = systemPrompt,
            userContent = userPrompt,
            length = 100,
            endpoint = endpoint,
            hisChat = emptyList(),
            chatModel = "0",
            roleName = "",
            userName = "",
            compulsorySettings = ""
        )
        val roleEmotional = response.content?.takeIf { it.isNotBlank() } ?: run {
            AppLogger.w(TAG, "情绪预判返回为空")
            return null
        }
        AppLogger.d(TAG, "预判情绪：$roleEmotional")

        // 6. 向量化预判情绪
//        val roleVector = try {
//            embeddingService.embedDocument(roleEmotional)
//        } catch (e: Exception) {
//            AppLogger.e(TAG, "情绪向量化失败", e)
//            return null
//        }
//
//        // 7. 获取全量情绪向量库
//        val allEmotions = emotionVectorInfoRepo.getAll()
//        if (allEmotions.isEmpty()) return null
//
//        // 8. 按 emotionType 分组，每组选余弦相似度最高的一条
//        val groupByType = allEmotions.groupBy { it.emotionType }
//        val bestPerType = mutableListOf<Pair<EmotionVectorInfoEntity, Float>>()
//        for ((_, list) in groupByType) {
//            var bestItem: EmotionVectorInfoEntity? = null
//            var bestSim = -1f
//            for (item in list) {
//                val vec = try {
//                    item.emotionVector.split(",").map { it.toFloat() }.toFloatArray()
//                } catch (e: Exception) {
//                    continue
//                }
//                if (vec.size != EmbeddingService.EMBEDDING_DIM) continue
//                val sim = embeddingService.cosineSimilarity(roleVector, vec)
//                if (sim > bestSim) {
//                    bestSim = sim
//                    bestItem = item
//                }
//            }
//            bestItem?.let { bestPerType.add(it to bestSim) }
//        }
//
//        // 9. 对 15 条候选按余弦值降序取前三
//        val top3 = bestPerType.sortedByDescending { it.second }.take(3)
//        if (top3.isEmpty()) return null
//        // 新增：阈值检查（0.85）
//        val THRESHOLD = 0.85f
//        if (top3.any { it.second < THRESHOLD }) {
//            val lowSims = top3.filter { it.second < THRESHOLD }
//            val details = top3.joinToString { (item, sim) ->
//                String.format("%.4f(%s: %s)", sim, item.emotionName, item.emotionSetting)
//            }
//            AppLogger.w(TAG, "情绪增强：存在 ${lowSims.size} 个余弦低于阈值 $THRESHOLD，详情: $details，直接使用预判情绪原文")
//            return roleEmotional
//        }
//
//        // 10. 根据选中的情绪数据拼接增强文本
//        val enhanceText = when (top3.size) {
//            1 -> {
//                val (item, sim) = top3[0]
//                "${roleCard.roleName}需要以${item.emotionName}为情绪基调，表现为${item.emotionSetting}"
//            }
//            2 -> {
//                val (item1, sim1) = top3[0]
//                val (item2, sim2) = top3[1]
//                val (base, other) = if (sim1 >= sim2) item1 to item2 else item2 to item1
//                "${roleCard.roleName}需要以${base.emotionName}为情绪基调，表现为${base.emotionSetting}，同时${other.emotionSetting}"
//            }
//            else -> {
//                val (itemMid, _) = top3[0]  // 第1条作为基调
//                val (itemFirst, _) = top3[1]
//                val (itemThird, _) = top3[2]
//                "${roleCard.roleName}需要以${itemMid.emotionName}为情绪基调，表现为${itemMid.emotionSetting}，同时${itemFirst.emotionSetting}+${itemThird.emotionSetting}"
//            }
//        }
//
//        AppLogger.d(TAG, "情绪增强文本：$enhanceText")
//        return enhanceText
        return roleEmotional
    }
}