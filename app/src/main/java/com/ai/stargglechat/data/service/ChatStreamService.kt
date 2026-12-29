// data/service/ChatStreamService.kt
package com.ai.stargglechat.data.service

import com.ai.stargglechat.data.util.SnowflakeIdGenerator
import com.ai.stargglechat.config.AppLogger
import com.ai.stargglechat.data.local.entity.ChatSummaryInfoEntity
import com.ai.stargglechat.data.local.entity.RoleCardEntity
import com.ai.stargglechat.data.local.entity.RoleCardSceneEntity
import com.ai.stargglechat.data.local.entity.UserDialogueHistoryEntity
import com.ai.stargglechat.data.local.entity.UserInfoEntity
import com.ai.stargglechat.data.repository.ChatSummaryInfoRepository
import com.ai.stargglechat.data.repository.RoleCardRepository
import com.ai.stargglechat.data.repository.RoleCardSceneRepository
import com.ai.stargglechat.data.repository.RoleLiveStateRepository
import com.ai.stargglechat.data.repository.UserDialogueHistoryRepository
import com.ai.stargglechat.data.repository.UserInfoRepository
import com.ai.stargglechat.data.util.DataTool
import com.ai.stargglechat.data.util.MessageVariants
import com.ai.stargglechat.data.util.PromptBuilder
import com.ai.stargglechat.data.util.RoleStateSchema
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
import com.ai.stargglechat.embedding.VectorCodec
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
    private val chatSummaryInfoRepo: ChatSummaryInfoRepository,
    private val deepSeekService: DeepSeekService,
    private val callModelStreamService: CallModelStreamService,
    private val llmConfigResolver: LlmConfigResolver,
    private val roleContentSummaryService: RoleContentSummaryService,
    private val roleCardSceneRepo: RoleCardSceneRepository,
    private val embeddingService: EmbeddingService,
    private val lorebookService: LorebookService,
    // 角色实时状态：读当前态用于 prompt 注入 + 每轮回复后启动异步状态更新
    private val roleLiveStateRepository: RoleLiveStateRepository,
    private val roleStateUpdateService: RoleStateUpdateService,
    // 单聊事件时间线（重回成功后同步事件变体归属；可空默认：旧构造点/测试无需改动）
    private val userDialogueEventRepository: com.ai.stargglechat.data.repository.UserDialogueEventRepository? = null
) {

    // 雪花 ID 生成器（可根据需要调整数据中心 ID 和机器 ID）
    private val snowflakeIdGenerator = SnowflakeIdGenerator(datacenterId = 0, workerId = 0)

    // 深度记忆 top-k 选择器（阈值/条数/截断常量见 DeepMemoryRecallSelector）
    private val recallSelector = DeepMemoryRecallSelector()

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

        // 流式聚合器：从原始 JSON 增量中提取 main_content，逐段 emit 给 UI
        val aggregator = ChatReplyStreamAggregator()
        val userContent = sendMap["SendMsg"] as? String ?: ""
        callModelStreamService.getModelResponseStream(
            systemContent = sendMap["SysSetting"] as? String ?: "",
            userContent = userContent,
            length = (sendMap["replyLengthEnd"] as? String)?.toIntOrNull() ?: 300,
            endpoint = endpoint,
            inparamSys = sendMap
        ).collect { chunk ->
            // 流式增量只按空串判断：空白 token（如独立空格）可能是正文的一部分，不能丢
            if (!chunk.isNullOrEmpty() && chunk != "null") {
                if (chunk.startsWith("错误:") || chunk.startsWith("SystemError,")) {
                    throw Exception(chunk)
                }

                aggregator.feed(chunk)?.let { emit(it) }
            }
        }
        aggregator.flushTail()?.let { emit(it) }

        // 流结束：流式路径取 summary_content；非流式/异形输出整包兜底补发一次
        val reply = aggregator.finish()
        if (reply.fullContent.isBlank()) {
            throw Exception("获取大模型返回信息失败")
        }
        reply.fallbackText?.let { emit(it) }

        // 流结束后，自动执行后处理（更新历史记录、触发总结等）
        handleReply(sendMap, reply.fullContent, reply.summaryContent)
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

        // 流式聚合器：从原始 JSON 增量中提取 main_content，逐段 emit 给 UI
        val aggregator = ChatReplyStreamAggregator()
        callModelStreamService.getModelResponseStream(
            systemContent = sendMap["SysSetting"] as? String ?: "",
            userContent = sendMap["SendMsg"] as? String ?: "",
            length = (sendMap["replyLengthEnd"] as? String)?.toIntOrNull() ?: 300,
            endpoint = endpoint,
            inparamSys = sendMap
        ).collect { chunk ->
            // 流式增量只按空串判断：空白 token（如独立空格）可能是正文的一部分，不能丢
            if (!chunk.isNullOrEmpty() && chunk != "null") {
                if (chunk.startsWith("错误:") || chunk.startsWith("SystemError,")) {
                    throw Exception(chunk)
                }

                aggregator.feed(chunk)?.let { emit(it) }
            }
        }
        aggregator.flushTail()?.let { emit(it) }

        // 流结束：流式路径取 summary_content；非流式/异形输出整包兜底补发一次
        val reply = aggregator.finish()
        if (reply.fullContent.isBlank()) {
            throw Exception("获取大模型返回信息失败")
        }
        reply.fallbackText?.let { emit(it) }

        // 流结束后自动后处理（重回路径：新回复作为新候选追加）
        handleReply(sendMap, reply.fullContent, reply.summaryContent, isRegenerate = true)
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
            // refinedFlag: "0"未精炼 "1"已精炼 "2"精炼中 "3"已过期(stale，晚到结果被丢弃)
            // "3" 落入 else：summaryFlag 保持 true，允许下一轮正常触发总结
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
            sceneId = sceneId,
            // 排除最近窗口 + 当前行：重回路径下被丢弃的旧回复行会掉出窗口
            //（systemDialogue 被清空），但其向量仍在库里，不排除会召回自我回声
            excludeHistoryIds = recentDialogues.map { it.historyId }.toSet() + historyId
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

        // 角色实时状态快照（无状态行/全空则空串，PromptBuilder 不渲染 <character_state> 段）
        val characterState = try {
            val stateRow = roleLiveStateRepository.getByScope(roleId, userId, sceneId)
            if (stateRow != null) {
                RoleStateSchema.renderForPrompt(RoleStateSchema.decode(stateRow.fieldsJson))
            } else {
                ""
            }
        } catch (e: Exception) {
            AppLogger.w(TAG, "角色实时状态读取失败，跳过注入", e)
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
            postHistoryInstructions = roleCard.postHistoryInstructions,
            characterState = characterState.takeIf { it.isNotBlank() }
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
        val finalSystem = "$aiSystem\n"

        // 用户消息处理
        var processedUserMsg = "${userInfo.userName}：$userMessage"
        processedUserMsg = DataTool.dealUserMessage(processedUserMsg,sceneCard.roleReplyLength)

        // 单人聊天固定 ChatModel=1：JSON 输出 + SSE 流式，main_content 增量提取播报、
        // summary_content 流结束后整包解析落库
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
        // 写前重读 + 定向 UPDATE 五列：并发后台任务写的 is_refined_summary/refining_dialogue/
        // embedding_vector 等列不会被发送前的快照覆盖
        val freshHistory = userDialogueHistoryRepo.getById(history.historyId) ?: history
        val variantState = if (isRegenerate) {
            val appended = MessageVariants.appendedWith(freshHistory, outmsg)
            appended.systemDialogueVariants to appended.systemDialogueVariantIndex
        } else {
            freshHistory.systemDialogueVariants to freshHistory.systemDialogueVariantIndex
        }
        userDialogueHistoryRepo.updateReplyState(
            historyId = history.historyId,
            systemDialogue = outmsg,
            isSuccess = "1",
            dialogueTime = System.currentTimeMillis(),
            systemDialogueVariants = variantState.first,
            systemDialogueVariantIndex = variantState.second
        )

        // 重回成功：新回复成为活跃变体，旧变体产出的事件置 SUPERSEDED（切回旧变体时由 switchVariant 恢复）
        if (isRegenerate) {
            val activeIndex = variantState.second
            if (activeIndex != null) {
                try {
                    userDialogueEventRepository?.syncActiveVariant(history.historyId, activeIndex)
                } catch (e: Exception) {
                    AppLogger.w(TAG, "重回后同步事件变体归属失败: historyId=${history.historyId}", e)
                }
            }
        }

        // 角色实时状态异步更新：每轮回复落库后独立异步 LLM 输出字段 patch；
        // 未配置模型/离线/解析失败静默跳过（状态表保持空），不依赖 isDeal
        if (roleCardScene != null && outmsg.isNotEmpty()) {
            try {
                roleStateUpdateService.startUpdate(roleId, userId, sceneId, history.historyId)
            } catch (e: Exception) {
                AppLogger.w(TAG, "启动角色状态更新失败: historyId=${history.historyId}", e)
            }
        }

        // 总结逻辑（场景卡缺失时跳过总结，但不影响回复落库）
        if (roleCardScene != null && !oldUserContent.isNullOrEmpty() && outmsg.isNotEmpty() &&
            (isDeal == "1" || isDeal == "2")
        ) {
            val paramMap = mutableMapOf<String, Any?>(
                "scene_id" to sceneId
            )

            // 三层记忆总结（与房间模式同口径）：三层 prompt 由总结服务组装（需查事件时间线与场景卡），
            // 这里只传未精炼对话原文
            val sysContent = "你是一个专业的对话记忆精炼助手。请严格按照用户提供的格式要求输出，不要添加额外评论。"
            roleContentSummaryService.startTask(
                roleCard = roleCard,
                hislist = listOf(history),
                sysContent = sysContent,
                userPerContent = oldUserContent,
                mode = "1",
                paramMap = paramMap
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
        val vectorStr = VectorCodec.encode(vector)
        // 定向 UPDATE：与总结任务的 isRefinedSummary/refiningDialogue 写回互不覆盖
        userDialogueHistoryRepo.updateEmbeddingVector(historyId, vectorStr)
        AppLogger.d(TAG, "语义向量已存储: historyId=$historyId, 维度=${vector.size}")
    }

    /**
     * 深度记忆检索：
     *  1. 用户消息长度 ≤ 4 字则跳过
     *  2. 场景的 userPerception 不为空才启用
     *  3. 使用 embedQuery 将用户消息转为向量
     *  4. 投影查询最近 QUERY_LIMIT 条带向量的历史记录，暴力余弦取 top-k
     *  5. 最近对话窗口内的记录被排除（已随 HisChat 注入，避免重复占 token）
     *
     * @return 渲染好的多条回忆文本（相似度降序带序号），未命中返回 null
     */
    private suspend fun recallDeepMemory(
        userMessage: String,
        userId: String,
        roleId: String,
        sceneId: String,
        excludeHistoryIds: Set<String>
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

        // 2. 投影查询最近的带向量记录（含对话文本，命中后可直接渲染）
        val refs = userDialogueHistoryRepo.getEmbeddingRefs(
            roleId, userId, sceneId, DeepMemoryRecallSelector.QUERY_LIMIT
        )
        if (refs.isEmpty()) return null

        // 3. top-k 选择（维度校验、窗口排除、阈值过滤均在选择器内）
        val candidates = refs.mapNotNull { ref ->
            VectorCodec.decode(ref.embeddingVector)?.let { vector ->
                RecallCandidate(
                    historyId = ref.historyId,
                    vector = vector,
                    userText = ref.userDialogue,
                    systemText = ref.systemDialogue
                )
            }
        }
        val memories = recallSelector.select(
            queryVector = queryVector,
            candidates = candidates,
            excludedHistoryIds = excludeHistoryIds,
            dim = EmbeddingService.EMBEDDING_DIM,
            cosine = embeddingService::cosineSimilarity
        )
        if (memories.isEmpty()) return null

        return DeepMemoryRecallSelector.renderMemories(memories)
    }
}