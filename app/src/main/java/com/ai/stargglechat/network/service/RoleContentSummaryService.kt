// services/RoleContentSummaryService.kt
package com.ai.stargglechat.services

import com.ai.stargglechat.data.util.SnowflakeIdGenerator
import com.ai.stargglechat.config.AppLogger
import com.ai.stargglechat.data.local.entity.*
import com.ai.stargglechat.data.repository.*
import com.ai.stargglechat.data.util.DataTool
import com.ai.stargglechat.network.llm.LlmConfigResolver
import com.ai.stargglechat.network.service.DeepSeekService
import kotlinx.coroutines.*

class RoleContentSummaryService(
    private val chatSummaryInfoRepository: ChatSummaryInfoRepository,
    private val userDialogueHistoryRepository: UserDialogueHistoryRepository,
    private val userDialogueHistorySummaryRepository: UserDialogueHistorySummaryRepository,
    private val roleCardRepository: RoleCardRepository,
    private val deepSeekService: DeepSeekService,
    // ========== 新增：注入场景仓库 ==========
    private val roleCardSceneRepository: RoleCardSceneRepository,
    private val llmConfigResolver: LlmConfigResolver
) {
    private val snowflakeIdGenerator = SnowflakeIdGenerator(datacenterId = 0, workerId = 0)
    companion object {
        private const val TAG = "RoleContentSummaryService"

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
        userPerContentOri: String,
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
                userPerContentOri = userPerContentOri,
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
                    userPerContentOri = "",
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
        userPerContentOri: String,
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
            "2" -> processMode2(freshRoleCard, freshHislist, sysContent, userPerContent, inparamSys, paramMap, userPerContentOri)
            "1" -> processMode1(freshRoleCard, freshHislist, sysContent, userPerContent, inparamSys, paramMap, userPerContentOri)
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
        paramMap: MutableMap<String, Any?>?,
        userPerContentOri: String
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
                chatSummaryInfoRepository.updateSummary(
                    chatSummary.copy(refinedFlag = "0")
                )
                return
            }

            val cleaned = cleanResponse(response)

            chatSummaryInfoRepository.updateSummary(
                chatSummary.copy(refinedFlag = "1", refiningDialogue = cleaned)
            )

            // ========== 修改：更新场景卡的 user_perception，而不是角色卡 ==========
            updateUserPerception(sceneId, cleaned)

            // 更新 hislist 中的 is_refined_summary 为 1
            for (his in hislist) {
                userDialogueHistoryRepository.update(
                    his.copy(isRefinedSummary = "1")
                )
            }

            if (paramMap?.get("90001") == "0") {
                refinedUserDiaSum(roleCard, hislist, userPerContentOri, inparamSys)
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
        paramMap: MutableMap<String, Any?>?,
        userPerContentOri: String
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

            userDialogueHistoryRepository.update(
                hislist[0].copy(isRefinedSummary = "2", refiningDialogue = "历史对话信息总结中...")
            )

            val chatSummaryId = snowflakeIdGenerator.nextIdString()
            val chatSummary = ChatSummaryInfoEntity(
                chatSummaryId = chatSummaryId,
                historyId = hislist[0].historyId,
                userId = roleCard.userId,
                roleId = roleCard.roleId,
                systemSetting = sysContent,
                refiningData = "根据历史对话记录使用第一人称更新旧陈述信息{{{$userPerContent}}}\n\n注意仅输出实际陈述内容，不要输出无关内容",
                refinedFlag = "2"
            )
            chatSummaryInfoRepository.createSummary(chatSummary)

            inparamSys["ChatModel"] = "0"
            val usermsg = "根据历史对话记录使用第一人称更新旧陈述信息{{{$userPerContent}}}\n\n注意仅输出实际陈述内容，不要输出无关内容\""
            val response = callDeepSeek(sysContent, usermsg, inparamSys, roleCard.userId)
            AppLogger.d(TAG, "历史聊天记录精炼结果信息: $response")

            if (response.isNullOrEmpty()) {
                chatSummaryInfoRepository.updateSummary(
                    chatSummary.copy(refinedFlag = "0")
                )
                return
            }

            val cleaned = cleanResponse(response)

            chatSummaryInfoRepository.updateSummary(
                chatSummary.copy(refinedFlag = "1", refiningDialogue = cleaned)
            )

            userDialogueHistoryRepository.update(
                hislist[0].copy(isRefinedSummary = "0", refiningDialogue = cleaned)
            )

            // ========== 修改：更新场景卡 user_perception ==========
            updateUserPerception(sceneId, cleaned)

            // 更新所有早于此记录的 is_refined，标记为已总结，如果总结失败不建议调用该方法，下一次会再次触发总结
            userDialogueHistoryRepository.updateAllIsRefined(
                hislist[0].roleId, hislist[0].userId, hislist[0].sceneId, hislist[0].historyId
            )

            if (paramMap?.get("90001") == "0") {
                refinedUserDiaSum(roleCard, hislist, userPerContentOri, inparamSys)
            }
        } catch (e: Exception) {
            AppLogger.e(TAG, "处理模式1失败", e)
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

            if (response.isNullOrEmpty()) {
                chatSummaryInfoRepository.updateSummary(
                    chatSummaryInfoRepository.getById(chatSummaryId)?.copy(refinedFlag = "0")
                        ?: return
                )
                return
            }

            val cleaned = cleanResponse(response)

            chatSummaryInfoRepository.updateSummary(
                chatSummaryInfoRepository.getById(chatSummaryId)?.copy(
                    refinedFlag = "1", refiningDialogue = cleaned
                ) ?: return
            )

            userDialogueHistoryRepository.update(
                hislist[0].copy(isRefinedSummary = "0", refiningDialogue = cleaned)
            )

            // ========== 修改：更新场景卡 user_perception ==========
            updateUserPerception(sceneId, cleaned)

            userDialogueHistoryRepository.updateAllIsRefined(
                hislist[0].roleId, hislist[0].userId, hislist[0].sceneId, hislist[0].historyId
            )
        } catch (e: Exception) {
            AppLogger.e(TAG, "处理模式3失败", e)
        }
    }

    private suspend fun refinedUserDiaSum(
        roleCard: RoleCardEntity,
        hislist: List<UserDialogueHistoryEntity>,
        userPerContentOri: String,
        inparamSys: MutableMap<String, Any>
    ) {
        try {
            val sumSysContent = "把角色对话内容以叙事的方式进行总结，内容简洁和保留重要细节，不要回复无关内容，我将直接把它作为角色记忆进行存储。"

            val response = callDeepSeek(sumSysContent, userPerContentOri, inparamSys, roleCard.userId)
            if (response.isNullOrEmpty()) return

            val summaryId = snowflakeIdGenerator.nextIdString()
            userDialogueHistorySummaryRepository.createSummary(
                UserDialogueHistorySummaryEntity(
                    userSummaryId = summaryId,
                    summaryType = "1",
                    historyId = hislist[0].historyId,
                    userId = roleCard.userId,
                    roleId = roleCard.roleId,
                    userRefiningDialogue = response
                )
            )
        } catch (e: Exception) {
            AppLogger.e(TAG, "历史深层记忆截留精炼失败", e)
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