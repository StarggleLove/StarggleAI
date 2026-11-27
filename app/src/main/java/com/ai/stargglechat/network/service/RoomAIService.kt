// network/service/RoomAIService.kt 暂时废弃，禁止关联操作任何代码
package com.ai.stargglechat.network.service

import com.ai.stargglechat.data.util.SnowflakeIdGenerator
import com.ai.stargglechat.config.AppLogger
import com.ai.stargglechat.data.local.entity.*
import com.ai.stargglechat.data.model.CommonDialogueDTO
import com.ai.stargglechat.data.repository.*
import com.ai.stargglechat.data.repository.adventure.RoomRoleTaskRepository
import com.ai.stargglechat.data.local.entity.adventure.RoomRoleTaskEntity
import com.ai.stargglechat.data.service.PersonaExtractionService
import com.ai.stargglechat.data.util.DataTool
import com.ai.stargglechat.data.util.DealJsonSchema
import com.ai.stargglechat.data.util.DealJsonSchema.userContentAddJson
import com.ai.stargglechat.data.util.PromptBuilder
import com.ai.stargglechat.data.service.LorebookMatcher
import com.ai.stargglechat.data.service.LorebookService
import com.ai.stargglechat.network.llm.LlmConfigResolver
import com.ai.stargglechat.network.llm.LlmEndpoint
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import org.json.JSONArray
//废弃服务
class RoomAIService(
    private val callModelStreamService: CallModelStreamService,
    private val userInfoRepository: UserInfoRepository,
    private val roleCardRepository: RoleCardRepository,
    private val roomCardRepository: RoomCardRepository,
    private val roomMemberRepository: RoomMemberRepository,
    private val roomDialogueHistoryRepository: RoomDialogueHistoryRepository,
    private val roomDialogueHistorySummaryRepository: RoomDialogueHistorySummaryRepository,
    private val roomDialogueEventRepository: RoomDialogueEventRepository,
    private val roomCardSceneRepository: RoomCardSceneRepository,
    private val roomRoleTaskRepository: RoomRoleTaskRepository,
    private val llmConfigResolver: LlmConfigResolver,
    private val deepSeekService: DeepSeekService = DeepSeekService(),
    private val lorebookService: LorebookService
) {
    private val snowflakeIdGenerator = SnowflakeIdGenerator(datacenterId = 0, workerId = 0)
    // 人设提取服务（将 role_card 长文本提炼为适合冒险模式的 ~300 字角色画像）
    private val personaExtractionService by lazy {
        PersonaExtractionService(deepSeekService, llmConfigResolver)
    }
    companion object {
        private const val TAG = "RoomAIService"

        /**
         * 将「」内部的嵌套「」替换为『』（按深度逐层替换）
         * 例如: 「我「爱」你」 → 「我『爱』你」
         */
        private fun replaceNestedCornerBrackets(text: String): String {
            val result = StringBuilder()
            var depth = 0
            for (char in text) {
                when (char) {
                    '「' -> {
                        if (depth > 0) {
                            result.append('『')
                        } else {
                            result.append(char)
                        }
                        depth++
                    }
                    '」' -> {
                        depth--
                        if (depth > 0) {
                            result.append('』')
                        } else {
                            result.append(char)
                        }
                    }
                    else -> result.append(char)
                }
            }
            return result.toString()
        }

        /** 清除大模型回复中的杂乱字符 */
        fun dealOutMsg(outmsg: String, roleName: String): String {
            if (outmsg.isEmpty()) return outmsg

            var msg = outmsg.trim()
                .replace("*", "")
                .replace("<", "(") //返回内容固定场景动作心理等细节用中文括号
                .replace(">", ")")
                .replace("\"", "")
                .replace("我:", "")
                .replace("『”", "「")
                .replace("』”", "」")
                .replace("。”", "”")
                .replace("。「”", "「")
                .replace("。」”", "」")
                .replace("“", "「")
                .replace("”", "」")
                .let { replaceNestedCornerBrackets(it) }
                .replace(Regex("」[\\r\\n]*「"), "」\n「")
                .replace("$roleName：", "")
                .replace("$roleName:", "")

            val roleNameTrimmed = roleName.replace(" ", "")
            msg = msg.replace("$roleNameTrimmed：", "")
                .replace("$roleNameTrimmed:", "")

            // 合并多个空白符
            msg = Regex("\\s+").replace(msg, " ")

            // 数字后面的)或）替换为逗号
            msg = Regex("(\\d+)[)）]").replace(msg, "$1，")

            // 优化重复标点
            msg = Regex("([，。！？])\\1+").replace(msg, "$1")
            msg = Regex("([！？])([！？。，])+").replace(msg, "$1")
            msg = Regex("([。，])([！？。，])+").replace(msg, "$1")
            msg = Regex("^[，。！？]+").replace(msg, "")

            // 末尾标点优化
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
    }

    // ========== 内部工具方法 ==========

    private data class AiCallResult(
        val success: Boolean,
        val content: String? = null,
        val errorMessage: String? = null
    )

    data class RoleReplyResult(
        val text: String,
        val summaryContent: String? = null
    )

    /**
     * 获取用于上下文组装的有效对话内容
     * - roleId=999（旁白Mark）：优先使用 summary_content
     * - 其他角色：长度超过500则使用 summary_content，否则使用 system_dialogue
     * - summary_content 为空时回退到 system_dialogue
     */
    private fun getEffectiveDialogue(entity: RoomDialogueHistoryEntity): String? {
        val dialogue = entity.systemDialogue ?: return null
        if (entity.roleId == "999") {
            return entity.summaryContent?.takeIf { it.isNotBlank() } ?: dialogue
        }
        if (dialogue.length > 500) {
            return entity.summaryContent?.takeIf { it.isNotBlank() } ?: dialogue
        }
        return dialogue
    }

    /**
     * 构建 callDeepSeek 所需的参数上下文
     */
    private data class DeepSeekContext(
        val inparamSys: MutableMap<String, Any?>,
        val endpoint: LlmEndpoint
    )

    private suspend fun buildDeepSeekContext(
        userId: String,
        extraParams: Map<String, Any>,
        modelId: String? = null
    ): DeepSeekContext? {
        val endpoint = llmConfigResolver.resolveText(userId)
        val userInfo = userInfoRepository.getByUserId(userId)
        var compulsory = userInfo?.compulsorySettings ?: ""
        if (compulsory.isNotBlank()) {
            val roleName = (extraParams["role_name"] as? String) ?: ""
            val userName = (extraParams["user_name"] as? String) ?: (userInfo?.userName ?: "")
            compulsory = compulsory.replace("{user}", userName).replace("{char}", roleName)
        }

        val hisChatList = (extraParams["his_chat"] as? List<CommonDialogueDTO>) ?: emptyList()
        val hisChatMaps = hisChatList.map { dto ->
            mapOf(
                "user_dialogue" to (dto.userDialogue ?: ""),
                "system_dialogue" to (dto.systemDialogue ?: "")
            )
        }

        val inparamSys = mutableMapOf<String, Any?>(
            "ChatModel" to ((extraParams["chat_model"] as? String) ?: "0"),
            "userName" to ((extraParams["user_name"] as? String) ?: ""),
            "roleName" to ((extraParams["role_name"] as? String) ?: ""),
            "compulsorySettings" to compulsory,
            "HisChat" to hisChatMaps
        )

        return DeepSeekContext(inparamSys, endpoint)
    }

    /**
     * 流式调用模型，返回原始文本块 Flow
     */
    private fun callDeepSeekStream(
        userId: String,
        systemContent: String,
        userContent: String,
        length: Int,
        extraParams: Map<String, Any>,
        modelId: String? = null,
        summaryCollector: ((String) -> Unit)? = null,
        sceneDataCollector: (suspend (Map<String, String>) -> Unit)? = null,
        taskDataCollector: (suspend (Map<String, String>) -> Unit)? = null
    ): Flow<String> = flow {
        val ctx = buildDeepSeekContext(userId, extraParams, modelId)
            ?: throw Exception("无法构建调用上下文")

        callModelStreamService.getModelResponseStream(
            systemContent = systemContent,
            userContent = userContent,
            length = length,
            endpoint = ctx.endpoint,
            inparamSys = ctx.inparamSys
        ).collect { chunk ->
            if (!chunk.isNullOrBlank() && chunk != "null") {
                if (chunk.startsWith("错误:") || chunk.startsWith("SystemError,")) {
                    throw Exception(chunk)
                }

                val chatModel = ctx.inparamSys["ChatModel"] as? String ?: "0"
                val trimmedChunk = chunk.trim()
                if (chatModel == "2" && trimmedChunk.contains("{")) {
                    val jsonStart = trimmedChunk.indexOf("{")
                    val jsonEnd = trimmedChunk.lastIndexOf("}")
                    if (jsonStart >= 0 && jsonEnd >= jsonStart) {
                        val json = trimmedChunk.substring(jsonStart, jsonEnd + 1)
                        if (json.startsWith("{")) {
                            AppLogger.d("完整返回报文：", chunk)

                            val jsonMap = DealJsonSchema.systemContentJsonToMap(json)
                            val roleName = ctx.inparamSys["roleName"] as? String
                            if (roleName != null && (roleName.contains("系统")||roleName.lowercase().contains("system"))) {
                                val taskName = jsonMap["task_name"]
                                val taskType = jsonMap["task_type"]
                                val taskDesc = jsonMap["task_desc"]
                                val completeCondition = jsonMap["complete_condition"]
                                val taskStatus = jsonMap["task_status"]
                                val taskReward = jsonMap["task_reward"]
                                val taskPenalty = if (jsonMap["task_penalty"].isNullOrEmpty()) "无" else jsonMap["task_penalty"]

                                taskDataCollector?.invoke(jsonMap)
                                emit("任务名称：「"+taskName+"」\n"+
                                        "任务类型：「"+taskType+"」\n"+
                                        "任务描述：「"+taskDesc+"」\n"+
                                        "完成条件：「"+completeCondition+"」\n"+
                                        "任务状态：「"+taskStatus+"」\n"+
                                        "任务奖励：「"+taskReward+"」\n"+
                                        "任务惩罚：「"+taskPenalty+"」"
                                )
                            }else{
                                val mainContent = jsonMap["main_content"]
                                if (!mainContent.isNullOrBlank()) {
                                    emit(mainContent)
                                    val summaryContent = jsonMap["summary_content"]
                                    if (!summaryContent.isNullOrBlank()) {
                                        summaryCollector?.invoke(summaryContent)
                                    }
                                    val sceneData = mapOf(
                                        "custom_content" to (jsonMap["custom_content"] ?: ""),
                                        "role_scene" to (jsonMap["role_scene"] ?: ""),
                                        "role_task" to (jsonMap["role_task"] ?: ""),
                                        "role_items" to (jsonMap["role_items"] ?: ""),
                                        "role_level" to (jsonMap["role_level"] ?: ""),
                                        "role_ability" to (jsonMap["role_ability"] ?: "")
                                    )
                                    sceneDataCollector?.invoke(sceneData)

                                } else {
                                    throw Exception("获取大模型返回信息失败")
                                }
                            }
                        } else {
                            emit(chunk)
                        }
                    } else {
                        emit(chunk)
                    }
                } else {
                    emit(chunk)
                }
            }
        }
    }

    /**
     * 调用 CallModelStreamService（对应原 call_deepseek）
     * 增加模型所有权校验、强制指令处理
     */
    private suspend fun callDeepSeek(
        userId: String,
        systemContent: String,
        userContent: String,
        length: Int,
        extraParams: Map<String, Any>,
        modelId: String? = null
    ): AiCallResult {
        return try {
            val result = StringBuilder()
            callDeepSeekStream(userId, systemContent, userContent, length, extraParams, modelId)
                .collect { chunk -> result.append(chunk) }
            AiCallResult(success = true, content = result.toString())
        } catch (e: Exception) {
            AppLogger.e(TAG, "调用模型失败", e)
            AiCallResult(success = false, errorMessage = e.message)
        }
    }

    // ========== 路由：决定哪些角色发言 ==========
    suspend fun routeNextSpeakers(
        userInfo: UserInfoEntity,
        roomCard: RoomCardEntity,
        members: List<RoomMemberEntity>,
        history: List<RoomDialogueHistoryEntity>,
        userMessage: String
    ): List<String> {
        val roleNames = members.map { it.roleName }
        val rolesStr = roleNames.joinToString("、")
        val historyText = buildString {
            for (h in history.takeLast(10)) {
                if (!h.userDialogue.isNullOrBlank()) {
                    appendLine("${userInfo.userName}：${h.userDialogue}")
                }
                val dialogue = getEffectiveDialogue(h)
                if (!dialogue.isNullOrBlank()) {
                    val speaker = h.roleName.ifBlank { "当前场景" }
                    appendLine("$speaker：$dialogue")
                }
            }
        }
        //会话层底部消息构造，用户最新消息：$userMessage
        val systemPrompt = """
            你是一个聊天室对话路由助手。
            场景设定：${roomCard.roomContent ?: ""}
            历史对话：
            $historyText
            请根据当前情景，决定接下来应该由哪些角色发言，优先指定用户对话的角色，注意“Mark”只在剧情陷入僵滞或高潮时放入角色名单。只返回一个JSON数组，包含应该发言的角色名字，例如["角色A", "角色B","Mark"]。请确保返回的名字与上面列出的角色名字完全一致，不要使用昵称或简称。至少一位角色，最多${members.size+1}位角色。不要输出任何其他文字。
        """.trimIndent()

        //router_list角色路由清单控制参数，暂时用于强制关闭思考模式
        val response = callDeepSeek(
            userId = userInfo.userId,
            systemContent = systemPrompt,
            userContent = "当前场景中有以下角色：$rolesStr、Mark。请输出发言角色名单，注意是完整的姓名。",
            length = 500,
            extraParams = mapOf("chat_model" to "0","router_list" to "1")
        )
        if (!response.success) {
            throw Exception(response.errorMessage)
        }

        var content = response.content?.trim() ?: ""
        content = content.removePrefix("```json").removeSuffix("```").trim()

        // 将 validNames 提取到这里，供 catch 块使用
        val validNames = members.map { it.roleName }.toSet() + "Mark"

        return try {
            val speakers = JSONArray(content)
            val result = mutableListOf<String>()
            for (i in 0 until speakers.length()) {
                val name = speakers.getString(i)
                if (name in validNames) {
                    result.add(name)
                } else {
                    val candidates = validNames.filter { name in it || it in name }
                    if (candidates.size == 1) {
                        result.add(candidates.first())
                    }
                }
            }
            result
        } catch (e: Exception) {
            // 解析失败，直接匹配包含的名字，并记录警告日志
            AppLogger.w(TAG, "解析路由结果失败，将使用模糊匹配，原始内容: ${e.message}")
            validNames.filter { it in content }
        }
    }

    // ========== 生成单个角色回复（流式） ==========
    private fun generateRoleReplyStream(
        userInfo: UserInfoEntity,
        roleInfo: RoleCardEntity,
        roomCard: RoomCardEntity,
        members: List<RoomMemberEntity>,
        history: List<RoomDialogueHistoryEntity>,
        userMessage: String,
        sceneId: String? = null,
        speakerNames: List<String> = emptyList(),
        summaryCollector: ((String) -> Unit)? = null,
        sharedRoleScene: String? = null
    ): Flow<String> = flow {
        // 查询场景卡
        val sceneCard = if (!sceneId.isNullOrBlank() && sceneId != "null") {
            try {
                roomCardSceneRepository.getSceneById(sceneId)
            } catch (e: Exception) {
                AppLogger.w(TAG, "查询场景卡失败:${e.message}")
                null
            }
        } else null
        val effectiveDialogueScene = sceneCard?.dialogueScene ?: roomCard.roomContent
        val effectiveSpecialContent = sceneCard?.specialContentSupplement ?: roomCard.specialContentSupplement

        val sceneDescription = effectiveDialogueScene ?: ""     // 原始场景描述，保持不变
        var sceneMemory: String? = null                          // 对话总结，独立于场景描述
        try {
            val latestSummary = roomDialogueHistorySummaryRepository.getLatestByRoomAndUser(
                roomCard.roomId, userInfo.userId, sceneId
            )
            if (latestSummary != null && !latestSummary.systemDialogueSummary.isNullOrBlank()) {
                sceneMemory = latestSummary.systemDialogueSummary
            }
        } catch (e: Exception) {
            AppLogger.w(TAG, "获取场景总结失败:${e.message}")
        }

        val roleReplyLength = sceneCard?.roleReplyLength ?: 200

        // 世界书：房间全部成员（含当前发言角色）union 召回；失败降级不阻断
        val lorebookBlock = try {
            val scanText = buildString {
                append(userMessage)
                history.forEach {
                    append("\n").append(it.userDialogue ?: "").append("\n").append(getEffectiveDialogue(it) ?: "")
                }
            }.takeLast(LorebookMatcher.MAX_SCAN_TEXT_LENGTH)
            lorebookService.matchAndBuild((members.map { it.roleId } + roleInfo.roleId).distinct(), userInfo.userId, scanText)
        } catch (e: Exception) {
            AppLogger.w(TAG, "世界书召回失败，跳过注入:${e.message}")
            ""
        }

        val sceneData = null  // room_member_scene_data 表已废弃
        // 当前角色自身无 role_scene 时，使用同轮次其他角色已生成的共享场景作为基准
        val effectiveRoleScene = sharedRoleScene
        val systemContent = PromptBuilder.setDarkCatRoomData(
            userName = userInfo.userName,
            roleName = roleInfo.roleName,
            modelName = "",
            customContent = roleInfo.customContent,
            roleMemory = roomCard.roleContent,
            specialContentSupplement = effectiveSpecialContent,
            worldSettingsStr = sceneDescription,
            sceneMemory = sceneMemory,
            // 用户名片：自我介绍 + 场景角色描述（自我介绍原先缺失，sceneCard 可空需安全调用）
            userBasicInfo = listOfNotNull(
                userInfo.userBasicInfo?.takeIf { it.isNotBlank() },
                sceneCard?.roleDesc?.takeIf { it.isNotBlank() }
            ).joinToString("；"),
            roleReplyLength = roleReplyLength,
            roomCustomContent = null,
            roomRoleScene = effectiveRoleScene,
            roomRoleTask = null,
            roomRoleItems = null,
            roomRoleLevel = null,
            roomRoleAbility = null,
            lorebookBlock = lorebookBlock.takeIf { it.isNotBlank() }
        )

        val hisChat = mutableListOf<CommonDialogueDTO>()
        for (h in history) {
            if (!h.userDialogue.isNullOrBlank()) {
                hisChat.add(CommonDialogueDTO(
                    userDialogue = "${userInfo.userName}：${h.userDialogue
                        .replace("（","<").replace("(","<")
                        .replace("）",">").replace(")",">")}",
                    systemDialogue = null
                ))
            }
            val dialogue = getEffectiveDialogue(h)
            if (!dialogue.isNullOrBlank()) {
                val speaker = h.roleName.ifBlank { "当前场景" }
                hisChat.add(CommonDialogueDTO(
                    userDialogue = null,
                    systemDialogue = "$speaker：${dialogue
                        .replace("（","<").replace("(","<")
                        .replace("）",">").replace(")",">")}"
                ))
            }
        }

        val extraParams = mapOf(
            "chat_model" to "2",
            "his_chat" to hisChat,
            "role_name" to roleInfo.roleName,
            "user_name" to userInfo.userName
        )

        val roleName = roleInfo.roleName
        var otherSpeakers = if (speakerNames.isNotEmpty()) {
            speakerNames.filter { it != roleName }
        } else {
            members.map { it.roleName }.filter { it != roleName }
        }
        var allRoles = members.map { it.roleName }.filter { it != roleName }
        if (otherSpeakers.isEmpty()) {
            otherSpeakers = allRoles
        }
        var otherSpeakersStr = otherSpeakers.joinToString("，")
        otherSpeakersStr = otherSpeakersStr.replace("Mark","")
        val interactHint = if (otherSpeakers.isNotEmpty()) {
            "识别最新对话场景内角色概况，保持所有角色之间的互动自然协调，角色有自己想要做的事，根据和${userInfo.userName}的相关度调整关注度即可。\n"
        } else ""
        val userMessageDeal = userMessage
            .replace("（","<").replace("(","<")
            .replace("）",">").replace(")",">")

        var userContent = //"${userInfo.userName}最新消息:$userMessageDeal\n\n" +
                "这是一个多角色扮演场景，识别${roleName}所在场景是否冲突，接下来回复的是${roleName}，只需要设计${roleName}回复。\n" +
                "${interactHint}" +
                "输出正文内容代入${roleName}视角，台词只有${roleName}说的。\n"+
                "根据系统设定返回json格式内容。"

        // 云服务端统一路由，均支持 JSON 格式返回
        userContent = userContentAddJson(roleInfo.roleName, userContent, roleReplyLength, "1")

        val replyLengthEnd = userInfo.replyLengthEnd?.toIntOrNull() ?: 200
        val calLength = if (replyLengthEnd < roleReplyLength) roleReplyLength else replyLengthEnd
        emitAll(callDeepSeekStream(
            userId = userInfo.userId,
            systemContent = systemContent,
            userContent = userContent,
            length = calLength,
            extraParams = extraParams,
            summaryCollector = summaryCollector,
            sceneDataCollector = null,  // room_member_scene_data 表已废弃
            taskDataCollector = taskDataCollector@{ data ->
                val taskName = data["task_name"]?.takeIf { it.isNotBlank() } ?: return@taskDataCollector
                val taskStatus = data["task_status"]?.takeIf { it.isNotBlank() }
                val taskType = data["task_type"]?.takeIf { it.isNotBlank() }
                val taskDesc = data["task_desc"]?.takeIf { it.isNotBlank() }
                val taskReward = data["task_reward"]?.takeIf { it.isNotBlank() }
                val taskPenalty = data["task_penalty"]?.takeIf { it.isNotBlank() }
                val completeCondition = data["complete_condition"]?.takeIf { it.isNotBlank() }

                // 按任务名去重：同 room + scene 下同名任务则更新，否则新增
                val existingTasks = roomRoleTaskRepository.getAll(
                    roomId = roomCard.roomId,
                    sceneId = sceneId ?: "",
                    taskName = taskName
                )
                val existing = existingTasks.firstOrNull { it.taskName == taskName }

                if (existing != null) {
                    val updated = existing.copy(
                        taskStatus = taskStatus ?: existing.taskStatus,
                        taskType = taskType ?: existing.taskType,
                        taskDesc = taskDesc ?: existing.taskDesc,
                        taskReward = taskReward ?: existing.taskReward,
                        taskPenalty = taskPenalty ?: existing.taskPenalty,
                        completeCondition = completeCondition ?: existing.completeCondition,
                        publisherNpc = roleInfo.roleName,
                        updatedAt = System.currentTimeMillis()
                    )
                    roomRoleTaskRepository.update(updated)
                    AppLogger.d(TAG, "系统任务已更新: taskId=${existing.taskId}, taskName=$taskName")
                } else {
                    val taskId = snowflakeIdGenerator.nextIdString()
                    val taskEntity = RoomRoleTaskEntity(
                        taskId = taskId,
                        roomId = roomCard.roomId,
                        sceneId = sceneId ?: "",
                        roleId = userInfo.userId,
                        publisherNpc = roleInfo.roleName,
                        taskName = taskName,
                        taskType = taskType,
                        taskDesc = taskDesc,
                        taskReward = taskReward,
                        taskPenalty = taskPenalty,
                        taskStatus = taskStatus,
                        completeCondition = completeCondition
                    )
                    roomRoleTaskRepository.save(taskEntity)
                    AppLogger.d(TAG, "系统任务已保存: taskId=$taskId, taskName=$taskName")
                }
            }
        ))
    }

    // ========== 生成单个角色回复 ==========
    suspend fun generateRoleReply(
        userInfo: UserInfoEntity,
        roleInfo: RoleCardEntity,
        roomCard: RoomCardEntity,
        members: List<RoomMemberEntity>,
        history: List<RoomDialogueHistoryEntity>,
        userMessage: String,
        sceneId: String? = null,
        speakerNames: List<String> = emptyList(),
        sharedRoleScene: String? = null
    ): RoleReplyResult {
        return try {
            val result = StringBuilder()
            var summaryContent: String? = null
            generateRoleReplyStream(userInfo, roleInfo, roomCard, members, history, userMessage, sceneId, speakerNames,
                summaryCollector = { summaryContent = it },
                sharedRoleScene = sharedRoleScene)
                .collect { chunk -> result.append(chunk) }
            RoleReplyResult(text = result.toString(), summaryContent = summaryContent)
        } catch (e: Exception) {
            val errorMsg = "生成角色 ${roleInfo.roleName} 回复失败: ${e.message}"
            AppLogger.e(TAG, errorMsg)
            throw Exception(errorMsg)
        }
    }

    // ========== 流式完整对话 ==========
    fun aiRoomReplyStream(
        userMessage: String,
        userId: String,
        roomId: String,
        roomCard: RoomCardEntity,
        members: List<RoomMemberEntity>,
        sceneId: String? = null
    ): Flow<Map<String, Any?>> = flow {
        val userInfo = userInfoRepository.getByUserId(userId)
            ?: throw Exception("用户不存在")

        val chatNo = snowflakeIdGenerator.nextIdString()

        // 1. 插入用户消息，获取自动生成的 roomHistoryId
        val userMsgEntity = RoomDialogueHistoryEntity(
            roomHistoryId = 0, // 自动生成
            roomId = roomId,
            userId = userId,
            roleId = null,
            roleName = userInfo.userName,
            roleHeadImg = userInfo.userHeadImg ?: "",
            sceneId = sceneId,
            chatNo = chatNo,
            userDialogue = userMessage,
            systemDialogue = null,
            isSuccess = "1",
            dialogueTime = System.currentTimeMillis(),
            isSensitive = 0
        )
        val createdUserMsg = roomDialogueHistoryRepository.create(userMsgEntity)
        val userHistoryId = createdUserMsg.roomHistoryId
        emit(mapOf("type" to "user_message", "roomHistoryId" to userHistoryId.toString()))

        try {
            // 2. 获取最近历史（仅成功记录，升序，限定场景，限制10条）
            val recent = roomDialogueHistoryRepository.getDialoguesByRoomAndUser(
                roomId = roomId,
                userId = userId,
                orderByAsc = true,
                onlySuccess = true,
                sceneId = sceneId,
                limit = 10
            )
            val contextHistory = recent.toMutableList()

            // 如果不足10条且有开场白，插入虚拟开场白
//            if (contextHistory.size < 10 && !roomCard.roomOpeningLine.isNullOrBlank()) {
//                val opening = RoomDialogueHistoryEntity(
//                    roomHistoryId = -1,
//                    roomId = roomId,
//                    userId = "",
//                    roleId = null,
//                    roleName = "",
//                    roleHeadImg = "",
//                    chatNo = "",
//                    userDialogue = null,
//                    systemDialogue = roomCard.roomOpeningLine,
//                    isSuccess = "1",
//                    dialogueTime = System.currentTimeMillis(),
//                    isSensitive = 0
//                )
//                contextHistory.add(0, opening)
//            }

            // 3. 路由（含重试机制）
            var speakerNames = try {
                routeNextSpeakers(
                    userInfo = userInfo,
                    roomCard = roomCard,
                    members = members,
                    history = contextHistory,
                    userMessage = userMessage
                )
            } catch (e: Exception) {
                AppLogger.e(TAG, "路由失败", e)
                updateUserMessageFailed(userHistoryId, "路由失败: ${e.message}")
                emit(mapOf("type" to "error", "message" to "路由失败: ${e.message}"))
                return@flow
            }

            if (speakerNames.isEmpty()) {
                AppLogger.w(TAG, "首次路由获取发言者列表为空，尝试重试一次")
                speakerNames = try {
                    routeNextSpeakers(
                        userInfo = userInfo,
                        roomCard = roomCard,
                        members = members,
                        history = contextHistory,
                        userMessage = userMessage
                    )
                } catch (e: Exception) {
                    AppLogger.e(TAG, "路由重试失败", e)
                    emptyList()
                }

                if (speakerNames.isEmpty()) {
                    AppLogger.w(TAG, "路由重试后发言者列表仍为空，从成员名单中随机选取一位")
                    val randomMember = members.randomOrNull()
                    if (randomMember != null) {
                        speakerNames = listOf(randomMember.roleName)
                        AppLogger.d(TAG, "随机选取发言者: ${randomMember.roleName}")
                    } else {
                        // 成员名单为空时，回退到旁白 Mark 主导叙事（单人冒险模式）
                        AppLogger.d(TAG, "成员名单为空，回退到旁白 Mark")
                        speakerNames = listOf("Mark")
                    }
                }
            }

            // 收集发言者信息
            val speakersInfo = speakerNames.mapNotNull { name ->
                if (name == "Mark") {
                    mapOf(
                        "roleId" to "999",
                        "roleName" to "Mark",
                        "roleHeadImg" to ""
                    )
                } else {
                    val member = members.find { it.roleName == name } ?: return@mapNotNull null
                    val role = roleCardRepository.getByRoleId(member.roleId)
                    mapOf(
                        "roleId" to member.roleId,
                        "roleName" to member.roleName,
                        "roleHeadImg" to (role?.roleHeadImg ?: "")
                    )
                }
            }
            AppLogger.d("router_roleList",speakerNames.toString())
            emit(mapOf("type" to "speakers", "speakers" to speakersInfo))

            // 4. 串行生成每个角色的回复
            val workingHistory = contextHistory.toMutableList()
            // 同轮次首个角色生成 role_scene 后，共享给后续角色作为场景基准
            var sharedRoleScene: String? = null
            for (name in speakerNames) {
                if (name == "Mark") {
                    val narratorResult = buildNarratorReply(
                        userInfo = userInfo,
                        roomCard = roomCard,
                        members = members,
                        history = workingHistory,
                        sceneId = sceneId
                    )
                    val reply = narratorResult.text
                    if (reply.isBlank()) {
                        AppLogger.w(TAG, "Mark回复为空，停止后续角色发言")
                        //updateUserMessageFailed(userHistoryId, "旁白Mark回复为空")
                        emit(mapOf("type" to "error", "message" to "内容获取失败或被第三方模型过滤"))
                        return@flow
                    }
                    val aiRecord = RoomDialogueHistoryEntity(
                        roomHistoryId = 0,
                        roomId = roomId,
                        userId = userId,
                        roleId = "999",
                        roleName = "Mark",
                        roleHeadImg = "",
                        sceneId = sceneId,
                        chatNo = chatNo,
                        userDialogue = null,
                        systemDialogue = reply,
                        isSuccess = "1",
                        dialogueTime = System.currentTimeMillis(),
                        isSensitive = 0,
                        summaryContent = narratorResult.summaryContent
                    )
                    val createdAiRecord = roomDialogueHistoryRepository.create(aiRecord)
                    workingHistory.add(createdAiRecord)
                    emit(
                        mapOf(
                            "roomHistoryId" to createdAiRecord.roomHistoryId.toString(),
                            "roomId" to roomId,
                            "userId" to userId,
                            "roleId" to "999",
                            "roleName" to "Mark",
                            "roleHeadImg" to "",
                            "chatNo" to chatNo,
                            "userDialogue" to null,
                            "systemDialogue" to reply,
                            "dialogueTime" to System.currentTimeMillis(),
                            "isSensitive" to 0,
                            "isSuccess" to "1",
                            "summaryContent" to narratorResult.summaryContent
                        )
                    )
                    continue
                }
                val member = members.find { it.roleName == name } ?: continue
                val roleInfo = roleCardRepository.getByRoleId(member.roleId) ?: continue

                val roleResult = generateRoleReply(
                    userInfo = userInfo,
                    roleInfo = roleInfo,
                    roomCard = roomCard,
                    members = members,
                    history = workingHistory,
                    userMessage = userMessage,
                    sceneId = sceneId,
                    speakerNames = speakerNames,
                    sharedRoleScene = sharedRoleScene
                )
                val reply = roleResult.text
                if (reply.isBlank()) {
                    AppLogger.w(TAG, "角色${name}回复为空，停止后续角色发言")
                    //updateUserMessageFailed(userHistoryId, "角色${name}回复为空")
                    emit(mapOf("type" to "error", "message" to "角色${name}回复内容获取失败或被第三方模型过滤"))
                    return@flow
                }

                // room_member_scene_data 表已废弃，role_scene 共享不再可用
                if (sharedRoleScene == null) {
                    sharedRoleScene = null
                }

                var cleanReply = dealOutMsg(reply, roleInfo.roleName)
                for (mn in members.map { it.roleName }) {
                    cleanReply = cleanReply.removePrefix("$mn：").removePrefix("$mn:")
                }

                // 存储 AI 回复
                val aiRecord = RoomDialogueHistoryEntity(
                    roomHistoryId = 0,
                    roomId = roomId,
                    userId = userId,
                    roleId = member.roleId,
                    roleName = member.roleName,
                    roleHeadImg = roleInfo.roleHeadImg,
                    sceneId = sceneId,
                    chatNo = chatNo,
                    userDialogue = null,
                    systemDialogue = cleanReply,
                    isSuccess = "1",
                    dialogueTime = System.currentTimeMillis(),
                    isSensitive = 0,
                    summaryContent = roleResult.summaryContent
                )
                val createdAiRecord = roomDialogueHistoryRepository.create(aiRecord)
                workingHistory.add(createdAiRecord)

                emit(
                    mapOf(
                        "roomHistoryId" to createdAiRecord.roomHistoryId.toString(),
                        "roomId" to roomId,
                        "userId" to userId,
                        "roleId" to member.roleId,
                        "roleName" to name,
                        "roleHeadImg" to roleInfo.roleHeadImg,
                        "chatNo" to chatNo,
                        "userDialogue" to null,
                        "systemDialogue" to cleanReply,
                        "dialogueTime" to System.currentTimeMillis(),
                        "isSensitive" to 0,
                        "isSuccess" to "1",
                        "summaryContent" to roleResult.summaryContent
                    )
                )
            }
        } catch (e: Exception) {
            AppLogger.e(TAG, "流式对话失败", e)
            //updateUserMessageFailed(userHistoryId, (e.message ?: "").take(500))
            emit(mapOf("type" to "error", "message" to e.message))
        }
    }

    private suspend fun updateUserMessageFailed(historyId: Int, reason: String) {
        val userMsg = roomDialogueHistoryRepository.getById(historyId)
        if (userMsg != null) {
            roomDialogueHistoryRepository.update(
                userMsg.copy(isSuccess = "0", systemDialogue = reason)
            )
        } else {
            AppLogger.w(TAG, "更新失败状态时，找不到用户消息记录 historyId=$historyId")
        }
    }

    // ========== 总结对话 ==========

    /**
     * 异步总结对话历史，生成场景/故事进展记忆。
     *
     * 三层记忆模型：
     * - Tier 0: 世界观基础（sceneCard.dialogueScene，不可变）
     * - Tier 1: 事件时间线（room_dialogue_events，只追加，FIFO上限20条）
     * - Tier 2: 叙事摘要（从 Tier 0+1+新对话重新生成，冒险≤1000字/普通≤400字）
     *
     * @param roomAdventureService 冒险模式服务（可选），用于摘要与结构化状态的轻量一致性验证
     */
    suspend fun summarizeConversation(
        roomId: String,
        userId: String,
        userInfo: UserInfoEntity,
        roomCard: RoomCardEntity,
        sceneId: String? = null,
        minDialogueCount: Int = 10,
        summaryType: String = "scene",
        roomAdventureService: com.ai.stargglechat.data.service.RoomAdventureService? = null
    ) {
        val isAdventure = summaryType == "adventure"
        withContext(Dispatchers.IO) {
            try {
                val members = roomMemberRepository.getMembersByRoom(roomId)

                // 1. 获取最新总结 + 并发防护：检查是否有进行中的总结
                val latestSummary = roomDialogueHistorySummaryRepository.getLatestByRoomAndUser(
                    roomId, userId, sceneId
                )
                if (latestSummary?.isRefined == "2") {
                    AppLogger.d(TAG, "已有进行中的总结任务，跳过")
                    return@withContext
                }
                val lastSummarizedId = latestSummary?.roomHistoryId?.toIntOrNull()

                // 2. 用 COUNT 判断是否达到阈值（避免全量加载）
                val totalCount = roomDialogueHistoryRepository.countDialoguesByRoomAndUser(
                    roomId, userId, onlySuccess = true, sceneId = sceneId
                )
                if (totalCount <= minDialogueCount) return@withContext

                // 3. 加载三层记忆上下文
                // Tier 0: 世界观基础（不可变）
                val sceneCard = if (!sceneId.isNullOrBlank() && sceneId != "null") {
                    try { roomCardSceneRepository.getSceneById(sceneId) } catch (_: Exception) { null }
                } else null
                val worldFoundation = sceneCard?.dialogueScene?.takeIf { it.isNotBlank() }
                    ?: roomCard.roomContent ?: ""

                // Tier 1: 事件时间线（不可变，逐条累积）
                val existingEvents = roomDialogueEventRepository.getEventsForSummary(roomId, userId)

                // Tier 2: 现有叙事摘要（连续性参考，如矛盾以事件时间为准）
                val existingMemory = latestSummary?.systemDialogueSummary?.takeIf { it.isNotBlank() } ?: ""

                // 加载需要总结的新对话
                val dialoguesToSummarize: List<RoomDialogueHistoryEntity>
                if (lastSummarizedId == null) {
                    dialoguesToSummarize = roomDialogueHistoryRepository.getDialoguesByRoomAndUser(
                        roomId, userId, orderByAsc = true, onlySuccess = true,
                        sceneId = sceneId, limit = minDialogueCount
                    )
                } else {
                    val newDialogues = roomDialogueHistoryRepository.getDialoguesByRoomAndUser(
                        roomId, userId, orderByAsc = true, onlySuccess = true,
                        sceneId = sceneId, limit = 50
                    ).filter { it.roomHistoryId > lastSummarizedId }
                    if (newDialogues.size <= minDialogueCount) return@withContext
                    dialoguesToSummarize = newDialogues.take(minDialogueCount)
                }

                // 构建对话文本
                val dialogueLines = dialoguesToSummarize.map {
                    val builder = StringBuilder()
                    if (!it.userDialogue.isNullOrBlank()) {
                        builder.appendLine("${userInfo.userName}（用户）：${it.userDialogue}")
                    }
                    if (!it.systemDialogue.isNullOrBlank()) {
                        val speaker = it.roleName.ifBlank { "当前场景" }
                        builder.appendLine("$speaker（角色）：${it.systemDialogue}")
                    }
                    builder.toString()
                }
                val dialogueText = dialogueLines.joinToString("\n")

                // 4. 构建三层 prompt
                val maxChars = if (isAdventure) 1000 else 400
                val systemContent: String
                val prompt: String

                if (isAdventure) {
                    systemContent = "你是一个冒险故事记录员。请严格按照用户提供的格式要求输出，不要添加额外评论。"
                } else {
                    systemContent = "你是一个专业的对话记忆精炼助手。请严格按照用户提供的格式要求输出，不要添加额外评论。"
                }

                prompt = buildString {
                    // Tier 0: 世界观基础
                    if (worldFoundation.isNotBlank()) {
                        appendLine("# 世界观基础（不变的事实，不得违背）")
                        appendLine("<world_foundation>")
                        appendLine(worldFoundation)
                        appendLine("</world_foundation>")
                        appendLine()
                    }

                    // Tier 1: 事件时间线
                    if (existingEvents.isNotBlank()) {
                        appendLine("# 已确认的事件时间线（以下是已发生的事实，核心信息必须保留）")
                        appendLine("<event_timeline>")
                        appendLine(existingEvents)
                        appendLine("</event_timeline>")
                        appendLine()
                    }

                    // Tier 2: 现有叙事摘要（参考）
                    if (existingMemory.isNotBlank()) {
                        appendLine("# 现有故事记忆（仅供连续性参考，如与事件时间线矛盾以事件时间线为准）")
                        appendLine("<current_memory>")
                        appendLine(existingMemory)
                        appendLine("</current_memory>")
                        appendLine()
                    }

                    // 新对话
                    appendLine("# 最新对话内容")
                    appendLine("<new_dialogues>")
                    appendLine(dialogueText)
                    appendLine("</new_dialogues>")
                    appendLine()

                    // 任务说明
                    appendLine("请完成两个任务：")
                    appendLine()
                    appendLine("任务一：从最新对话中提取关键事件")
                    appendLine("每条事件一行，格式：- 事件描述 | 地点变更 | 物品变化 | 任务进展")
                    appendLine("只记录有明确变化的事件，不记录对话中的闲聊、猜测或未发生的事。")
                    appendLine("每条事件不超过80字。如果最新对话中没有值得记录的事件，输出 - 无新事件")
                    appendLine()
                    appendLine("任务二：生成更新的${if (isAdventure) "故事进展记忆" else "场景描述"}")
                    appendLine("要求：")
                    appendLine("- 世界观基础是不变的事实，不得违背")
                    if (existingEvents.isNotBlank()) {
                        appendLine("- 事件时间线中的每个事件的核心信息必须保留（不得遗漏或扭曲）")
                    }
                    if (existingMemory.isNotBlank()) {
                        appendLine("- 现有故事记忆仅供连续性参考，如与事件时间线矛盾，一律以事件时间线为准")
                    }
                    appendLine("- 新对话内容中，如果存在内部矛盾，优先采用更具体、更直接的信息")
                    appendLine("- 将新旧信息自然融合为连贯叙事")
                    if (isAdventure) {
                        appendLine("- 重点：记录关键事件（去了哪里、做了什么、遇到了谁）、地点变化、获得或失去的物品、任务进展、重要的世界状态变化")
                    }
                    appendLine("- 不超过${maxChars}字")
                    appendLine()
                    appendLine("输出格式（严格遵守）：")
                    appendLine("[EVENTS]")
                    appendLine("- 事件内容...")
                    appendLine("[SUMMARY]")
                    appendLine("${if (isAdventure) "故事进展记忆" else "场景描述"}内容（${maxChars}字以内）")
                }

                // 5. 创建 summary 占位记录
                val summaryId = snowflakeIdGenerator.nextIdString()
                val lastDialogue = dialoguesToSummarize.last()
                val newSummary = RoomDialogueHistorySummaryEntity(
                    dialogueSummaryId = summaryId,
                    roomId = roomId,
                    userId = userId,
                    roomHistoryId = lastDialogue.roomHistoryId.toString(),
                    chatNo = lastDialogue.chatNo,
                    sceneId = sceneId?.takeIf { it.isNotBlank() && it != "null" },
                    systemDialogueSummary = "",
                    isRefined = "0"
                )
                roomDialogueHistorySummaryRepository.createSummary(newSummary)

                // 标记为精炼中
                roomDialogueHistorySummaryRepository.updateSummary(
                    newSummary.copy(isRefined = "2")
                )

                // 6. 调用 AI 总结
                val response = callDeepSeek(
                    userId = userId,
                    systemContent = systemContent,
                    userContent = prompt,
                    length = 1500,
                    extraParams = mapOf(
                        "chat_model" to "0",
                        "his_chat" to emptyList<CommonDialogueDTO>(),
                        "role_name" to "",
                        "user_name" to ""
                    )
                )
                if (!response.success) {
                    AppLogger.e(TAG, "对话总结调用失败: ${response.errorMessage}")
                    roomDialogueHistorySummaryRepository.updateSummary(
                        newSummary.copy(isRefined = "3")
                    )
                    return@withContext
                }

                val rawResponse = response.content ?: ""

                // 7. 解析 LLM 响应
                val (newEvents, summaryContent) = parseSummarizationResponse(rawResponse, maxChars)

                // 8. 存储事件日志（FIFO）
                if (newEvents.isNotEmpty()) {
                    try {
                        val eventEntities = newEvents.map { eventText ->
                            RoomDialogueEventEntity(
                                eventId = roomDialogueEventRepository.nextId(),
                                roomId = roomId,
                                userId = userId,
                                sceneId = sceneId?.takeIf { it.isNotBlank() && it != "null" },
                                eventText = eventText,
                                sourceHistoryId = lastDialogue.roomHistoryId.toString()
                            )
                        }
                        roomDialogueEventRepository.appendEvents(eventEntities, roomId, userId)
                    } catch (e: Exception) {
                        AppLogger.w(TAG, "事件日志存储失败: ${e.message}")
                    }
                }

                // 9. 轻量验证（冒险模式）
                var finalSummary = summaryContent
                if (isAdventure && roomAdventureService != null && sceneId != null) {
                    finalSummary = verifySummaryAgainstState(
                        summary = finalSummary,
                        userId = userId,
                        roomId = roomId,
                        sceneId = sceneId,
                        roomAdventureService = roomAdventureService
                    )
                }

                // 10. 更新总结为已完成
                roomDialogueHistorySummaryRepository.updateSummary(
                    newSummary.copy(systemDialogueSummary = finalSummary, isRefined = "1")
                )
            } catch (e: Exception) {
                AppLogger.e(TAG, "总结失败", e)
            }
        }
    }

    /**
     * 解析 LLM 响应，提取 [EVENTS] 和 [SUMMARY] 区块。
     * 容错：如果 LLM 没有按格式输出，返回空事件列表 + 整个响应作为摘要。
     */
    private fun parseSummarizationResponse(raw: String, maxSummaryChars: Int): Pair<List<String>, String> {
        val events = mutableListOf<String>()
        val summaryLines = mutableListOf<String>()
        var section: String? = null

        for (line in raw.lines()) {
            val trimmed = line.trim()
            when {
                trimmed.startsWith("[EVENTS]") -> section = "events"
                trimmed.startsWith("[SUMMARY]") -> section = "summary"
                section == "events" && trimmed.startsWith("-") -> {
                    val eventText = trimmed.removePrefix("-").trim()
                    if (eventText.isNotBlank() && eventText != "无新事件") {
                        events.add(eventText)
                    }
                }
                section == "summary" -> summaryLines.add(line)
            }
        }

        // Fallback: 如果 LLM 没有输出 [EVENTS]/[SUMMARY] 标记，直接用整个响应作为摘要
        val summary = if (summaryLines.isNotEmpty()) {
            summaryLines.joinToString("\n").trim().take(maxSummaryChars)
        } else if (events.isEmpty()) {
            raw.trim().take(maxSummaryChars)
        } else {
            raw.substringAfter("[SUMMARY]").trim().take(maxSummaryChars)
        }

        return events to summary
    }

    /**
     * 轻量级验证：检查叙述性摘要是否与结构化冒险状态矛盾。
     * 使用正则匹配进行快速检查，不发起额外的 LLM 调用。
     */
    private suspend fun verifySummaryAgainstState(
        summary: String,
        userId: String,
        roomId: String,
        sceneId: String,
        roomAdventureService: com.ai.stargglechat.data.service.RoomAdventureService
    ): String {
        try {
            val state = roomAdventureService.getUserFullState(userId, roomId, sceneId) ?: return summary
            val adventure = state["adventure"] as? Map<*, *>
                ?: return summary
            val currentMap = adventure["now_map_id"] as? String ?: return summary

            // 匹配地点变更模式
            val locationPattern = Regex("""(来到|进入|到达|前往|返回|离开|在)(了?)([^\s，。,\.]{2,8})""")
            val mentionedLocations = locationPattern.findAll(summary)
                .map { it.groupValues[3] }
                .filter { it.length >= 2 }
                .toList()

            val corrections = mutableListOf<String>()
            for (mentioned in mentionedLocations.distinct()) {
                if (mentioned.isNotBlank() &&
                    !currentMap.contains(mentioned) &&
                    !mentioned.contains(currentMap)
                ) {
                    corrections.add("提及位置「$mentioned」与记录「$currentMap」不一致")
                }
            }

            if (corrections.isNotEmpty()) {
                return "$summary\n[注：${corrections.joinToString("；")}]"
            }
        } catch (e: Exception) {
            AppLogger.w(TAG, "总结验证失败: ${e.message}")
        }
        return summary
    }

    // ========== 指定角色回复 ==========
    suspend fun generateSpecifiedRoleReply(
        userId: String,
        roomId: String,
        roleId: String,
        roomCard: RoomCardEntity,
        members: List<RoomMemberEntity>,
        systemInstruction: String? = null,
        sceneId: String? = null
    ): Map<String, Any?> {
        val userInfo = userInfoRepository.getByUserId(userId)
            ?: throw Exception("用户不存在")
        val roleInfo = roleCardRepository.getByRoleId(roleId)
            ?: throw Exception("角色不存在")

        val history = roomDialogueHistoryRepository.getDialoguesByRoomAndUser(
            roomId, userId, orderByAsc = true, onlySuccess = true, sceneId = sceneId, limit = 10
        ).toMutableList()

        val userMessage = systemInstruction
            ?: "请根据当前对话情境，自然地接续对话，说一句符合你角色设定的话。"

        val roleResult = generateRoleReply(
            userInfo = userInfo,
            roleInfo = roleInfo,
            roomCard = roomCard,
            members = members,
            history = history,
            userMessage = userMessage,
            sceneId = sceneId
        )

        // 清理回复：去除 <think> 标签
        var reply = roleResult.text
        reply = Regex("<think>.*?</think>", RegexOption.DOT_MATCHES_ALL).replace(reply, "")
        reply = dealOutMsg(reply, roleInfo.roleName)
        for (m in members) {
            reply = reply.removePrefix("${m.roleName}：").removePrefix("${m.roleName}:")
        }

        val chatNo = snowflakeIdGenerator.nextIdString()
        val aiRecord = RoomDialogueHistoryEntity(
            roomHistoryId = 0,
            roomId = roomId,
            userId = userId,
            roleId = roleId,
            roleName = roleInfo.roleName,
            roleHeadImg = roleInfo.roleHeadImg,
            sceneId = sceneId,
            chatNo = chatNo,
            userDialogue = null,
            systemDialogue = reply,
            isSuccess = "1",
            dialogueTime = System.currentTimeMillis(),
            isSensitive = 0,
            summaryContent = roleResult.summaryContent
        )
        val createdAiRecord = roomDialogueHistoryRepository.create(aiRecord)

        return mapOf(
            "room_history_id" to createdAiRecord.roomHistoryId,
            "room_id" to roomId,
            "user_id" to userId,
            "role_id" to roleId,
            "role_name" to roleInfo.roleName,
            "role_head_img" to roleInfo.roleHeadImg,
            "chat_no" to chatNo,
            "system_dialogue" to reply,
            "dialogue_time" to System.currentTimeMillis(),
            "summaryContent" to roleResult.summaryContent
        )
    }

    // ========== 指定角色回复（流式） ==========
    fun generateSpecifiedRoleReplyStream(
        userId: String,
        roomId: String,
        roleId: String,
        roomCard: RoomCardEntity,
        members: List<RoomMemberEntity>,
        systemInstruction: String? = null,
        sceneId: String? = null
    ): Flow<Map<String, Any?>> = flow {
        val userInfo = userInfoRepository.getByUserId(userId)
            ?: throw Exception("用户不存在")
        val roleInfo = roleCardRepository.getByRoleId(roleId)
            ?: throw Exception("角色不存在")

        val history = roomDialogueHistoryRepository.getDialoguesByRoomAndUser(
            roomId, userId, orderByAsc = true, onlySuccess = true, sceneId = sceneId, limit = 10
        ).toMutableList()

        val userMessage = systemInstruction
            ?: "请根据当前对话情境，自然地接续对话，说一句符合你角色设定的话。"

        val fullText = StringBuilder()
        var summaryContent: String? = null
        try {
            generateRoleReplyStream(
                userInfo = userInfo,
                roleInfo = roleInfo,
                roomCard = roomCard,
                members = members,
                history = history,
                userMessage = userMessage,
                sceneId = sceneId,
                summaryCollector = { summaryContent = it }
            ).collect { chunk ->
                fullText.append(chunk)
                emit(mapOf("type" to "chunk", "text" to chunk))
            }
        } catch (e: Exception) {
            emit(mapOf("type" to "error", "message" to e.message))
            return@flow
        }

        var reply = fullText.toString()
        reply = Regex("<think>.*?</think>", RegexOption.DOT_MATCHES_ALL).replace(reply, "")
        reply = dealOutMsg(reply, roleInfo.roleName)
        for (m in members) {
            reply = reply.removePrefix("${m.roleName}：").removePrefix("${m.roleName}:")
        }

        val chatNo = snowflakeIdGenerator.nextIdString()
        val aiRecord = RoomDialogueHistoryEntity(
            roomHistoryId = 0,
            roomId = roomId,
            userId = userId,
            roleId = roleId,
            roleName = roleInfo.roleName,
            roleHeadImg = roleInfo.roleHeadImg,
            sceneId = sceneId,
            chatNo = chatNo,
            userDialogue = null,
            systemDialogue = reply,
            isSuccess = "1",
            dialogueTime = System.currentTimeMillis(),
            isSensitive = 0,
            summaryContent = summaryContent
        )
        val createdAiRecord = roomDialogueHistoryRepository.create(aiRecord)

        emit(mapOf(
            "type" to "complete",
            "room_history_id" to createdAiRecord.roomHistoryId,
            "room_id" to roomId,
            "user_id" to userId,
            "role_id" to roleId,
            "role_name" to roleInfo.roleName,
            "role_head_img" to roleInfo.roleHeadImg,
            "chat_no" to chatNo,
            "system_dialogue" to reply,
            "dialogue_time" to System.currentTimeMillis(),
            "summaryContent" to summaryContent
        ))
    }

    // ========== 旁白Mark场景回复（流式，roleId=999） ==========
    fun generateSceneReplyStream(
        userId: String,
        roomId: String,
        roomCard: RoomCardEntity,
        members: List<RoomMemberEntity>,
        systemInstruction: String? = null,
        sceneId: String? = null
    ): Flow<Map<String, Any?>> = flow {
        val userInfo = userInfoRepository.getByUserId(userId)
            ?: throw Exception("用户不存在")

        val history = roomDialogueHistoryRepository.getDialoguesByRoomAndUser(
            roomId, userId, orderByAsc = true, onlySuccess = true, sceneId = sceneId, limit = 10
        ).toMutableList()

        val fullText = StringBuilder()
        var summaryContent: String? = null
        try {
            buildNarratorReplyStream(
                userInfo = userInfo,
                roomCard = roomCard,
                members = members,
                history = history,
                sceneId = sceneId,
                systemInstruction = systemInstruction,
                summaryCollector = { summaryContent = it }
            ).collect { chunk ->
                fullText.append(chunk)
                emit(mapOf("type" to "chunk", "text" to chunk))
            }
        } catch (e: Exception) {
            emit(mapOf("type" to "error", "message" to e.message))
            return@flow
        }

        var reply = fullText.toString()
        reply = Regex("<think>.*?</think>", RegexOption.DOT_MATCHES_ALL).replace(reply, "")
        reply = dealOutMsg(reply, "Mark")

        val chatNo = snowflakeIdGenerator.nextIdString()
        val aiRecord = RoomDialogueHistoryEntity(
            roomHistoryId = 0,
            roomId = roomId,
            userId = userId,
            roleId = "999",
            roleName = "Mark",
            roleHeadImg = "",
            sceneId = sceneId,
            chatNo = chatNo,
            userDialogue = null,
            systemDialogue = reply,
            isSuccess = "1",
            dialogueTime = System.currentTimeMillis(),
            isSensitive = 0,
            summaryContent = summaryContent
        )
        val createdAiRecord = roomDialogueHistoryRepository.create(aiRecord)

        emit(mapOf(
            "type" to "complete",
            "room_history_id" to createdAiRecord.roomHistoryId,
            "room_id" to roomId,
            "user_id" to userId,
            "role_id" to "999",
            "role_name" to "Mark",
            "role_head_img" to "",
            "chat_no" to chatNo,
            "system_dialogue" to reply,
            "dialogue_time" to System.currentTimeMillis(),
            "summaryContent" to summaryContent
        ))
    }

    // ========== 旁白Mark回复文本生成（流式） ==========
    private fun buildNarratorReplyStream(
        userInfo: UserInfoEntity,
        roomCard: RoomCardEntity,
        members: List<RoomMemberEntity>,
        history: List<RoomDialogueHistoryEntity>,
        sceneId: String? = null,
        systemInstruction: String? = null,
        summaryCollector: ((String) -> Unit)? = null
    ): Flow<String> = flow {
        val sceneCard = if (!sceneId.isNullOrBlank() && sceneId != "null") {
            try {
                roomCardSceneRepository.getSceneById(sceneId)
            } catch (e: Exception) {
                AppLogger.w(TAG, "查询场景卡失败:${e.message}")
                null
            }
        } else null
        val effectiveDialogueScene = sceneCard?.dialogueScene ?: roomCard.roomContent
        val effectiveSpecialContent = sceneCard?.specialContentSupplement ?: roomCard.specialContentSupplement

        var sceneDescription = effectiveDialogueScene ?: ""
        try {
            val latestSummary = roomDialogueHistorySummaryRepository.getLatestByRoomAndUser(
                roomCard.roomId, userInfo.userId, sceneId
            )
            if (latestSummary != null && !latestSummary.systemDialogueSummary.isNullOrBlank()) {
                sceneDescription = latestSummary.systemDialogueSummary
            }
        } catch (e: Exception) {
            AppLogger.w(TAG, "获取场景总结失败:${e.message}")
        }

        val hisChat = mutableListOf<CommonDialogueDTO>()
        for (h in history) {
            if (!h.userDialogue.isNullOrBlank()) {
                hisChat.add(CommonDialogueDTO(
                    userDialogue = "${userInfo.userName}：${h.userDialogue
                        .replace("（","<").replace("(","<")
                        .replace("）",">").replace(")",">")}",
                    systemDialogue = null
                ))
            }
            val dialogue = getEffectiveDialogue(h)
            if (!dialogue.isNullOrBlank()) {
                val speaker = h.roleName.ifBlank { "当前场景" }
                hisChat.add(CommonDialogueDTO(
                    userDialogue = null,
                    systemDialogue = "$speaker：${dialogue
                        .replace("（","<").replace("(","<")
                        .replace("）",">").replace(")",">")}"
                ))
            }
        }
        val sceneBotReplyLength = sceneCard?.sceneBotReplyLength ?: 300

        // 世界书：房间成员 union 召回（旁白同样需要世界设定）；失败降级不阻断
        val lorebookBlock = try {
            val roleIds = members.map { it.roleId }.distinct()
            val scanText = buildString {
                history.forEach {
                    append("\n").append(it.userDialogue ?: "").append("\n").append(getEffectiveDialogue(it) ?: "")
                }
            }.takeLast(LorebookMatcher.MAX_SCAN_TEXT_LENGTH)
            if (roleIds.isEmpty() || scanText.isBlank()) "" else {
                lorebookService.matchAndBuild(roleIds, userInfo.userId, scanText)
            }
        } catch (e: Exception) {
            AppLogger.w(TAG, "世界书召回失败，跳过注入:${e.message}")
            ""
        }

        val systemContent = PromptBuilder.setSceneRoleData(
            userInfo = userInfo,
            roleName = "Mark",
            modelName = "",
            customContent = "擅长在世界场景中根据剧情和角色续写剧情中段，" +
                    "不强行结尾，严格承接上文最后一句话的情节，不跳脱，保持文风一致。",
            roleMemory = roomCard.roleContent,
            specialContentSupplement = effectiveSpecialContent,
            worldSettingsStr = sceneDescription,
            userBasicInfo = userInfo.userBasicInfo,
            sceneBotReplyLength = sceneBotReplyLength,
            lorebookBlock = lorebookBlock.takeIf { it.isNotBlank() }
        )

        var userMessage=""
        if(userInfo.ctrlByScene==0){
            userMessage += "禁止操控"+userInfo.userName+"主动说话和主动做出动作，可以描述环境和 NPC 的言行\n\n"
        }else{
            userMessage += "允许操控"+userInfo.userName+"主动说话和主动做出动作，可以描述环境和 NPC 的言行\n\n"
        }

        //${allRoles} 所有角色
        val allRoles = members.map { it.roleName }
        userMessage += systemInstruction
            ?: ("""根据已有剧情推进新剧情，不要重复剧情和台词，根据系统设定返回json格式内容。""")

        // 云服务端统一路由，均支持 JSON 格式返回报文
        userMessage = userContentAddJson(userInfo.userName,userMessage,sceneBotReplyLength,"2")
        val replyLengthEnd = userInfo.replyLengthEnd?.toIntOrNull() ?: 200
        val callLength = if (replyLengthEnd < sceneBotReplyLength) sceneBotReplyLength else replyLengthEnd
        emitAll(callDeepSeekStream(
            userId = userInfo.userId,
            systemContent = systemContent,
            userContent = userMessage,
            length = callLength,
            extraParams = mapOf(
                "chat_model" to "2",
                "his_chat" to hisChat,
                "role_name" to "Mark",
                "user_name" to userInfo.userName
            ),
            summaryCollector = summaryCollector,
            sceneDataCollector = null  // room_member_scene_data 表已废弃
        ))
    }

    // ========== 旁白回复文本生成（供路由流和指定旁白接口共用） ==========
    private suspend fun buildNarratorReply(
        userInfo: UserInfoEntity,
        roomCard: RoomCardEntity,
        members: List<RoomMemberEntity>,
        history: List<RoomDialogueHistoryEntity>,
        sceneId: String? = null,
        systemInstruction: String? = null
    ): RoleReplyResult {
        return try {
            val result = StringBuilder()
            var summaryContent: String? = null
            buildNarratorReplyStream(userInfo, roomCard, members, history, sceneId, systemInstruction,
                summaryCollector = { summaryContent = it })
                .collect { chunk -> result.append(chunk) }
            var reply = result.toString()
            reply = Regex("<think>.*?</think>", RegexOption.DOT_MATCHES_ALL).replace(reply, "")
            reply = dealOutMsg(reply, "Mark")
            RoleReplyResult(text = reply, summaryContent = summaryContent)
        } catch (e: Exception) {
            val errorMsg = "Mark回复生成失败: ${e.message}"
            AppLogger.e(TAG, errorMsg)
            throw Exception(errorMsg)
        }
    }

    // ========== 旁白Mark场景回复 (roleId=999) ==========
    suspend fun generateSceneReply(
        userId: String,
        roomId: String,
        roomCard: RoomCardEntity,
        members: List<RoomMemberEntity>,
        systemInstruction: String? = null,
        sceneId: String? = null
    ): Map<String, Any?> {
        val userInfo = userInfoRepository.getByUserId(userId)
            ?: throw Exception("用户不存在")

        val history = roomDialogueHistoryRepository.getDialoguesByRoomAndUser(
            roomId, userId, orderByAsc = true, onlySuccess = true, sceneId = sceneId, limit = 10
        ).toMutableList()

        val narratorResult = buildNarratorReply(
            userInfo = userInfo,
            roomCard = roomCard,
            members = members,
            history = history,
            sceneId = sceneId,
            systemInstruction = systemInstruction
        )
        val reply = narratorResult.text

        val chatNo = snowflakeIdGenerator.nextIdString()
        val aiRecord = RoomDialogueHistoryEntity(
            roomHistoryId = 0,
            roomId = roomId,
            userId = userId,
            roleId = "999",
            roleName = "旁白",
            roleHeadImg = "",
            sceneId = sceneId,
            chatNo = chatNo,
            userDialogue = null,
            systemDialogue = reply,
            isSuccess = "1",
            dialogueTime = System.currentTimeMillis(),
            isSensitive = 0,
            summaryContent = narratorResult.summaryContent
        )
        val createdAiRecord = roomDialogueHistoryRepository.create(aiRecord)

        return mapOf(
            "room_history_id" to createdAiRecord.roomHistoryId,
            "room_id" to roomId,
            "user_id" to userId,
            "role_id" to "999",
            "role_name" to "旁白",
            "role_head_img" to "",
            "chat_no" to chatNo,
            "system_dialogue" to reply,
            "dialogue_time" to System.currentTimeMillis(),
            "summaryContent" to narratorResult.summaryContent
        )
    }
}