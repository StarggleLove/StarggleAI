// services/RoleContentSummaryService.kt
package com.ai.stargglechat.services

import com.ai.stargglechat.data.util.SnowflakeIdGenerator
import com.ai.stargglechat.config.AppLogger
import com.ai.stargglechat.data.local.entity.*
import com.ai.stargglechat.data.repository.*
import com.ai.stargglechat.data.service.AdventureAgentService
import com.ai.stargglechat.data.util.DataTool
import com.ai.stargglechat.network.llm.LlmConfigResolver
import com.ai.stargglechat.network.service.DeepSeekService
import kotlinx.coroutines.*

class RoleContentSummaryService(
    private val chatSummaryInfoRepository: ChatSummaryInfoRepository,
    private val userDialogueHistoryRepository: UserDialogueHistoryRepository,
    private val roleCardRepository: RoleCardRepository,
    private val deepSeekService: DeepSeekService,
    // ========== 新增：注入场景仓库 ==========
    private val roleCardSceneRepository: RoleCardSceneRepository,
    private val llmConfigResolver: LlmConfigResolver,
    // ========== 单聊事件时间线（三层记忆 Tier 1） ==========
    private val userDialogueEventRepository: UserDialogueEventRepository
) {
    private val snowflakeIdGenerator = SnowflakeIdGenerator(datacenterId = 0, workerId = 0)
    companion object {
        private const val TAG = "RoleContentSummaryService"

        /** Tier 2 滚动角色认知的字符上限（对齐房间模式叙事摘要的量级） */
        private const val SUMMARY_MAX_CHARS = 600

        /** 清理 DeepSeek 响应中的 <think> 标签 */
        fun cleanResponse(content: String): String {
            return Regex("<think>.*?</think>", RegexOption.DOT_MATCHES_ALL).replace(content, "").trim()
        }
    }

    /**
     * 启动异步总结任务（对应 start_role_content_summary_task）
     */
    fun startTask(
        roleCard: RoleCardEntity,
        hislist: List<UserDialogueHistoryEntity>,
        sysContent: String,
        userPerContent: String,
        mode: String,
        paramMap: MutableMap<String, Any?>? = null
    ) {
        val exceptionHandler = CoroutineExceptionHandler { _, throwable ->
            AppLogger.e(TAG, "总结任务未捕获异常，角色: ${roleCard.roleId}", throwable)
        }
        CoroutineScope(Dispatchers.IO + SupervisorJob() + exceptionHandler).launch {
            processSummary(
                roleCard = roleCard,
                hislist = hislist,
                sysContent = sysContent,
                userPerContent = userPerContent,
                mode = mode,
                paramMap = paramMap
            )
        }
    }

    /**
     * 检查并重试失败的总结（模式3触发）
     */
    suspend fun checkAndRetryFailedSummary(
        roleId: String,
        userId: String,
        sceneId: String,
        roleCard: RoleCardEntity,
        paramMap: MutableMap<String, Any?>? = null
    ) {
        try {
            val chatSummaryFlag = chatSummaryInfoRepository.getChatSummaryFlag(roleId, userId, sceneId)
                ?: return

            if (chatSummaryFlag.refinedFlag == "2") {
                return
            } else if (chatSummaryFlag.refinedFlag == "0") {
                val failedSummary = chatSummaryInfoRepository.getById(chatSummaryFlag.chatSummaryId)
                    ?: return

                val dummyHistory = UserDialogueHistoryEntity(
                    historyId = failedSummary.historyId ?: "",
                    userId = userId,
                    roleId = roleId,
                    sceneId = sceneId,
                    userDialogue = "",
                    systemDialogue = failedSummary.chatSummaryId,
                    isSuccess = "1",
                    isRefined = "0",
                    isRefinedSummary = "0",
                    isSensitive = 0
                )

                val hislist = listOf(dummyHistory)
                paramMap?.put("scene_id", sceneId)
                startTask(
                    roleCard = roleCard,
                    hislist = hislist,
                    sysContent = failedSummary.systemSetting,
                    userPerContent = failedSummary.refiningData,
                    mode = "3",
                    paramMap = paramMap
                )
            }
        } catch (e: Exception) {
            AppLogger.e(TAG, "检查并重试失败精炼任务时出错", e)
        }
    }

    /**
     * 处理总结（核心，对应 process_summary）
     */
    suspend fun processSummary(
        roleCard: RoleCardEntity,
        hislist: List<UserDialogueHistoryEntity>,
        sysContent: String,
        userPerContent: String,
        mode: String,
        paramMap: MutableMap<String, Any?>? = null
    ) {
        val freshRoleCard: RoleCardEntity
        val freshHislist: List<UserDialogueHistoryEntity>
        try {
            freshRoleCard = roleCardRepository.getByRoleId(roleCard.roleId) ?: run {
                AppLogger.e(TAG, "未找到角色卡：${roleCard.roleId}")
                return
            }
            freshHislist = hislist.mapNotNull {
                try {
                    userDialogueHistoryRepository.getById(it.historyId)
                } catch (e: Exception) {
                    AppLogger.e(TAG, "获取历史记录条目失败: ${it.historyId}", e)
                    null
                }
            }
            if (freshHislist.isEmpty()) {
                AppLogger.e(TAG, "未找到任何有效历史记录")
                return
            }
        } catch (e: Exception) {
            AppLogger.e(TAG, "处理总结时加载数据失败", e)
            return
        }

        val inparamSys = mutableMapOf<String, Any>(
            "RoleName" to freshRoleCard.roleName,
            "ChatModel" to "0"
        )

        when (mode) {
            "2" -> processMode2(freshRoleCard, freshHislist, sysContent, userPerContent, inparamSys, paramMap)
            "1" -> processMode1(freshRoleCard, freshHislist, sysContent, userPerContent, inparamSys, paramMap)
            "3" -> processMode3(freshRoleCard, freshHislist, sysContent, userPerContent, inparamSys, paramMap)
            else -> AppLogger.w(TAG, "未知的总结模式: $mode")
        }
    }

    // ========== 所有更新 user_perception 的操作改为更新场景卡 ==========
    private suspend fun updateUserPerception(sceneId: String?, newPerception: String) {
        if (!sceneId.isNullOrBlank()) {
            roleCardSceneRepository.updateUserPerception(sceneId, newPerception)
        }
    }

    private suspend fun processMode2(
        roleCard: RoleCardEntity,
        hislist: List<UserDialogueHistoryEntity>,
        sysContent: String,
        userPerContent: String,
        inparamSys: MutableMap<String, Any>,
        paramMap: MutableMap<String, Any?>?
    ) {
        try {
            val usermsg = "把以下内容转换为第一人称陈述形式：{{{$userPerContent}}}\n\n注意仅输出实际陈述内容，不要输出无关内容"
            val sceneId = paramMap?.get("scene_id") as? String ?: ""

            val chatSummaryId = snowflakeIdGenerator.nextIdString()
            val chatSummary = ChatSummaryInfoEntity(
                chatSummaryId = chatSummaryId,
                historyId = hislist[0].historyId,
                userId = roleCard.userId,
                roleId = roleCard.roleId,
                systemSetting = sysContent,
                refiningData = usermsg,
                refinedFlag = "2"
            )
            chatSummaryInfoRepository.createSummary(chatSummary)

            inparamSys["ChatModel"] = "0"
            val response = callDeepSeek(sysContent, usermsg, inparamSys, roleCard.userId)
            AppLogger.d(TAG, "首次角色认知精炼结果信息: $response")

            if (response.isNullOrEmpty()) {
                chatSummaryInfoRepository.updateRefineResult(chatSummaryId, "0", null)
                return
            }

            val cleaned = cleanResponse(response)

            chatSummaryInfoRepository.updateRefineResult(chatSummaryId, "1", cleaned)

            // ========== 修改：更新场景卡的 user_perception，而不是角色卡 ==========
            updateUserPerception(sceneId, cleaned)

            // 更新 hislist 中的 is_refined_summary 为 1（定向更新，不整实体覆盖）
            for (his in hislist) {
                userDialogueHistoryRepository.updateSummaryState(his.historyId, "1", his.refiningDialogue)
            }
        } catch (e: Exception) {
            AppLogger.e(TAG, "处理模式2失败", e)
        }
    }

    private suspend fun processMode1(
        roleCard: RoleCardEntity,
        hislist: List<UserDialogueHistoryEntity>,
        sysContent: String,
        userPerContent: String,
        inparamSys: MutableMap<String, Any>,
        paramMap: MutableMap<String, Any?>?
    ) {
        try {
            val sceneId = paramMap?.get("scene_id") as? String ?: return

            val chatSummaryFlag = chatSummaryInfoRepository.getChatSummaryFlag(
                roleCard.roleId, roleCard.userId, sceneId
            )
            if (chatSummaryFlag?.refinedFlag == "2") {
                AppLogger.d(TAG, "存在正在精炼的信息，当前精炼被拒绝，historyId=${hislist[0].historyId}")
                return
            }

            userDialogueHistoryRepository.updateSummaryState(
                hislist[0].historyId, "2", "历史对话信息总结中..."
            )

            val chatSummaryId = snowflakeIdGenerator.nextIdString()
            val usermsg = buildThreeTierSummaryPrompt(roleCard, sceneId, userPerContent)
            val chatSummary = ChatSummaryInfoEntity(
                chatSummaryId = chatSummaryId,
                historyId = hislist[0].historyId,
                userId = roleCard.userId,
                roleId = roleCard.roleId,
                systemSetting = sysContent,
                refiningData = usermsg,
                refinedFlag = "2"
            )
            chatSummaryInfoRepository.createSummary(chatSummary)

            inparamSys["ChatModel"] = "0"
            val response = callDeepSeek(sysContent, usermsg, inparamSys, roleCard.userId)
            AppLogger.d(TAG, "历史聊天记录精炼结果信息: $response")

            if (response.isNullOrEmpty()) {
                chatSummaryInfoRepository.updateRefineResult(chatSummaryId, "0", null)
                return
            }

            val cleaned = cleanResponse(response)

            chatSummaryInfoRepository.updateRefineResult(chatSummaryId, "1", cleaned)

            // 三层记忆：拆出关键事件入时间线（Tier 1）与更新后的角色认知（Tier 2）
            val (newEvents, newPerception) = AdventureAgentService.parseMemoryResponse(cleaned, SUMMARY_MAX_CHARS)
            persistExtractedEvents(roleCard, sceneId, hislist[0].historyId, newEvents)

            // 摘要为空时保留旧认知，避免把角色认知清空（事件已入时间线，下轮可重建）
            if (newPerception.isNotBlank()) {
                updateUserPerception(sceneId, newPerception)
            }

            // 对话记录只存解析后的认知文本；带 [EVENTS] 标记的原文会经导出/UI 数据面泄漏
            userDialogueHistoryRepository.updateSummaryState(
                hislist[0].historyId, "0", newPerception.ifBlank { cleaned }
            )

            // 更新所有早于此记录的 is_refined，标记为已总结，如果总结失败不建议调用该方法，下一次会再次触发总结
            userDialogueHistoryRepository.updateAllIsRefined(
                hislist[0].roleId, hislist[0].userId, hislist[0].sceneId, hislist[0].historyId
            )
        } catch (e: Exception) {
            AppLogger.e(TAG, "处理模式1失败", e)
        }
    }

    /**
     * 构建三层记忆总结 prompt（分层口径对齐 RoomAIService.summarizeConversation）：
     * Tier 0 世界观基础（不可变事实）→ Tier 1 事件时间线（已确认事实）→
     * Tier 2 旧角色认知（连续性参考，与时间线矛盾时以时间线为准）→ 新对话。
     * 输出 [EVENTS]/[SUMMARY] 两段，由 [AdventureAgentService.parseMemoryResponse] 解析。
     */
    private suspend fun buildThreeTierSummaryPrompt(
        roleCard: RoleCardEntity,
        sceneId: String,
        newDialogues: String
    ): String {
        val sceneCard = try {
            roleCardSceneRepository.getSceneById(sceneId)
        } catch (_: Exception) {
            null
        }
        val worldFoundation = sceneCard?.dialogueScene?.takeIf { it.isNotBlank() } ?: roleCard.dialogueScene ?: ""
        val oldPerception = sceneCard?.userPerception?.takeIf { it.isNotBlank() } ?: roleCard.userPerception ?: ""
        val eventTimeline = try {
            userDialogueEventRepository.getEventsForSummary(roleCard.roleId, roleCard.userId)
        } catch (_: Exception) {
            ""
        }

        return buildString {
            if (worldFoundation.isNotBlank()) {
                appendLine("# 世界观基础（不变的事实，不得违背）")
                appendLine("<world_foundation>")
                appendLine(worldFoundation)
                appendLine("</world_foundation>")
                appendLine()
            }
            if (eventTimeline.isNotBlank()) {
                appendLine("# 已确认的事件时间线（以下是已发生的事实，核心信息必须保留）")
                appendLine("<event_timeline>")
                appendLine(eventTimeline)
                appendLine("</event_timeline>")
                appendLine()
            }
            if (oldPerception.isNotBlank()) {
                appendLine("# 现有角色认知（仅供连续性参考，如与事件时间线矛盾，一律以事件时间线为准）")
                appendLine("<current_memory>")
                appendLine(oldPerception)
                appendLine("</current_memory>")
                appendLine()
            }
            appendLine("# 最新对话内容")
            appendLine("<new_dialogues>")
            appendLine(newDialogues)
            appendLine("</new_dialogues>")
            appendLine()
            appendLine("请完成两个任务：")
            appendLine()
            appendLine("任务一：从最新对话中提取关键事件")
            appendLine("每条事件一行，格式：- 事件描述")
            appendLine("只记录有明确变化的事实（去了哪里、做了什么、获得了什么、关系与态度变化），不记录闲聊、猜测或未发生的事。")
            appendLine("每条事件不超过80字。如果没有值得记录的事件，输出 - 无新事件")
            appendLine()
            appendLine("任务二：以${roleCard.roleName}的第一人称生成更新后的角色认知")
            appendLine("要求：")
            appendLine("- 世界观基础是不变的事实，不得违背")
            appendLine("- 事件时间线中的每个事件的核心信息必须保留（不得遗漏或扭曲）")
            appendLine("- 现有角色认知仅供连续性参考，如与事件时间线矛盾，一律以事件时间线为准")
            appendLine("- 新旧信息自然融合为连贯的第一人称陈述")
            appendLine("- 不超过${SUMMARY_MAX_CHARS}字")
            appendLine()
            appendLine("输出格式（严格遵守）：")
            appendLine("[EVENTS]")
            appendLine("- 事件内容...")
            appendLine("[SUMMARY]")
            appendLine("角色认知内容（${SUMMARY_MAX_CHARS}字以内）")
        }
    }

    /** 事件落库：失败仅告警，不阻塞摘要写回（口径同 RoomAIService.summarizeConversation） */
    private suspend fun persistExtractedEvents(
        roleCard: RoleCardEntity,
        sceneId: String,
        sourceHistoryId: String,
        events: List<String>
    ) {
        if (events.isEmpty()) return
        try {
            val entities = events.map { eventText ->
                UserDialogueEventEntity(
                    eventId = userDialogueEventRepository.nextId(),
                    roleId = roleCard.roleId,
                    userId = roleCard.userId,
                    sceneId = sceneId.takeIf { it.isNotBlank() },
                    eventText = eventText,
                    sourceHistoryId = sourceHistoryId
                )
            }
            userDialogueEventRepository.appendEvents(entities, roleCard.roleId, roleCard.userId)
        } catch (e: Exception) {
            AppLogger.w(TAG, "事件时间线存储失败", e)
        }
    }

    private suspend fun processMode3(
        roleCard: RoleCardEntity,
        hislist: List<UserDialogueHistoryEntity>,
        sysContent: String,
        userPerContent: String,
        inparamSys: MutableMap<String, Any>,
        paramMap: MutableMap<String, Any?>?
    ) {
        try {
            val sceneId = paramMap?.get("scene_id") as? String ?: return
            inparamSys["ChatModel"] = "0"
            val response = callDeepSeek(sysContent, userPerContent, inparamSys, roleCard.userId)

            val chatSummaryId = hislist[0].systemDialogue ?: return

            val existingSummary = chatSummaryInfoRepository.getById(chatSummaryId) ?: return

            if (response.isNullOrEmpty()) {
                chatSummaryInfoRepository.updateRefineResult(chatSummaryId, "0", existingSummary.refiningDialogue)
                return
            }

            val cleaned = cleanResponse(response)

            chatSummaryInfoRepository.updateRefineResult(chatSummaryId, "1", cleaned)

            // 重试跑的是 mode1 存下的三层 prompt，输出同样是 [EVENTS]/[SUMMARY] 两段：
            // 必须同样拆解——标记原文写进 user_perception 会逐字回流后续所有 prompt，污染角色认知
            val (newEvents, newPerception) = AdventureAgentService.parseMemoryResponse(cleaned, SUMMARY_MAX_CHARS)
            persistExtractedEvents(roleCard, sceneId, hislist[0].historyId, newEvents)

            // ========== 修改：更新场景卡 user_perception ==========
            if (newPerception.isNotBlank()) {
                updateUserPerception(sceneId, newPerception)
            }

            userDialogueHistoryRepository.updateSummaryState(
                hislist[0].historyId, "0", newPerception.ifBlank { cleaned }
            )

            userDialogueHistoryRepository.updateAllIsRefined(
                hislist[0].roleId, hislist[0].userId, hislist[0].sceneId, hislist[0].historyId
            )
        } catch (e: Exception) {
            AppLogger.e(TAG, "处理模式3失败", e)
        }
    }

    private suspend fun callDeepSeek(
        system: String,
        usermsg: String,
        inparamSys: MutableMap<String, Any>,
        userId: String
    ): String? {
        return try {
            AppLogger.d(TAG, "调用 DeepSeek 开始")
            AppLogger.d(TAG, "系统定义：$system")
            AppLogger.d(TAG, "用户对话：$usermsg")

            val endpoint = llmConfigResolver.resolveText(userId)
            val response = deepSeekService.getModelResponse(
                systemContent = system,
                userContent = usermsg,
                length = 1000,
                endpoint = endpoint,
                hisChat = emptyList(),
                chatModel = (inparamSys["ChatModel"] as? String) ?: "0",
                roleName = inparamSys["RoleName"] as? String ?: "",
                userName = "",
                compulsorySettings = "",
                params = inparamSys
            )

            AppLogger.d(TAG, "调用 DeepSeek 结束")
            if (!response.success) {
                AppLogger.e(TAG, "调用 DeepSeek 失败: ${response.errorMessage}")
                return null
            }
            response.content
        } catch (e: Exception) {
            AppLogger.e(TAG, "调用 DeepSeek 失败", e)
            null
        }
    }
}