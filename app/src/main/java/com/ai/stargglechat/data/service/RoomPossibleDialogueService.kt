// services/RoomPossibleDialogueService.kt
package com.ai.stargglechat.services

import android.util.Log
import com.ai.stargglechat.config.AppLogger
import com.ai.stargglechat.data.local.entity.RoomDialogueHistoryEntity
import com.ai.stargglechat.data.repository.*
import com.ai.stargglechat.network.llm.LlmConfigResolver
import com.ai.stargglechat.network.service.DeepSeekService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 聊天室通过大模型建议用户回复选项
 */
class RoomPossibleDialogueService(
    private val roomDialogueHistoryRepository: RoomDialogueHistoryRepository,
    private val roomCardRepository: RoomCardRepository,
    private val userInfoRepository: UserInfoRepository,
    private val deepSeekService: DeepSeekService,
    private val roomCardSceneRepository: RoomCardSceneRepository,
    private val llmConfigResolver: LlmConfigResolver
) {
    companion object {
        private const val TAG = "RoomPossibleDialogueService"
        private const val CONTEXT_DIALOGUE_COUNT = 5 // 取最近 N 条 AI 对话作为上下文
    }

    /**
     * 获取 AI 生成的用户建议回复（首次获取）
     */
    suspend fun getPossibleDialogues(
        userId: String,
        roomId: String,
        sceneId: String?
    ): Result<List<String>> {
        return possibleDialogueLogic(userId, roomId, sceneId)
    }

    /**
     * 换一批建议回复
     */
    suspend fun refreshPossibleDialogues(
        userId: String,
        roomId: String,
        sceneId: String?
    ): Result<List<String>> {
        return possibleDialogueLogic(userId, roomId, sceneId)
    }

    // ---------- 核心逻辑 ----------
    private suspend fun possibleDialogueLogic(
        userId: String,
        roomId: String,
        sceneId: String?
    ): Result<List<String>> = withContext(Dispatchers.IO) {
        try {
            Log.d(TAG, "possibleDialogueLogic: 开始, userId=$userId, roomId=$roomId, sceneId=$sceneId")

            // 1. 获取房间信息
            val roomCard = roomCardRepository.getByRoomId(roomId)
            if (roomCard == null) {
                Log.e(TAG, "possibleDialogueLogic: 房间不存在, roomId=$roomId")
                return@withContext Result.failure(Exception("房间不存在"))
            }
            Log.d(TAG, "possibleDialogueLogic: 获取房间信息成功, roomName=${roomCard.roomName}")

            // 2. 获取用户信息
            val userInfo = userInfoRepository.getByUserId(userId)
            if (userInfo == null) {
                Log.e(TAG, "possibleDialogueLogic: 用户不存在, userId=$userId")
                return@withContext Result.failure(Exception("用户不存在"))
            }
            Log.d(TAG, "possibleDialogueLogic: 获取用户信息成功, userName=${userInfo.userName}")

            // 2.5 获取房间场景设定（dialogueScene）
            val roomCardScene = if (sceneId != null) {
                roomCardSceneRepository.getSceneById(sceneId)
            } else {
                roomCardSceneRepository.getByUserAndRoom(userId, roomId)
            }
            val dialogueScene = roomCardScene?.dialogueScene?.takeIf { it.isNotBlank() }
            Log.d(TAG, "possibleDialogueLogic: dialogueScene=${dialogueScene?.length}chars, from sceneId=${roomCardScene?.sceneId}")

            // 3. 获取最近的对话记录，构造摘要上下文
            val recentDialogues = roomDialogueHistoryRepository.getDialoguesByRoomAndUser(
                roomId = roomId,
                userId = userId,
                onlySuccess = true,
                sceneId = sceneId?.takeIf { it.isNotBlank() },
                limit = CONTEXT_DIALOGUE_COUNT * 4 // 取足够多的记录，后续提取有效对话
            )
            Log.d(TAG, "possibleDialogueLogic: 获取对话记录数=${recentDialogues.size}")

            // 4. 提取有效对话内容（优先使用 summary_content）
            val effectiveDialogues = recentDialogues
                .filter { !it.systemDialogue.isNullOrBlank() }
                .mapNotNull { getEffectiveDialogue(it) }
                .takeLast(CONTEXT_DIALOGUE_COUNT)

            if (effectiveDialogues.isEmpty()) {
                Log.w(TAG, "possibleDialogueLogic: 无有效对话内容")
                return@withContext Result.success(emptyList())
            }
            Log.d(TAG, "possibleDialogueLogic: 有效对话数=${effectiveDialogues.size}")

            // 5. 构建上下文（使用 summary_content 摘要拼接）
            val contextSummary = effectiveDialogues.joinToString("\n---\n") { it }
            Log.d(TAG, "possibleDialogueLogic: 上下文摘要长度=${contextSummary.length}")

            // 6. 构建 prompt 并调用 AI
            val params = buildPossibleDialoguePrompt(
                contextSummary = contextSummary,
                userName = userInfo.userName,
                roomName = roomCard.roomName,
                dialogueScene = dialogueScene
            )
            val systemContent = params["systemContent"] ?: ""
            val userContent = params["userContent"] ?: ""
            Log.d(TAG, "possibleDialogueLogic: 准备调用DeepSeek, systemContent长度=${systemContent.length}")

            // 7. 调用 DeepSeek
            val rawResponse = callDeepSeekForSuggestions(userId, systemContent, userContent)
            Log.d(TAG, "possibleDialogueLogic: DeepSeek响应长度=${rawResponse.length}")
            if (rawResponse.startsWith("SystemError")) {
                AppLogger.e(TAG, "AI 调用失败: $rawResponse")
                return@withContext Result.failure(Exception(rawResponse))
            }

            // 8. 处理输出
            val outputMsg = processDialogueOutput(rawResponse, userInfo.userName ?: "")

            // 9. 分割建议列表
            val suggestions = splitByNumberedPrefix(outputMsg)
                .ifEmpty { listOf(outputMsg) }
            Log.d(TAG, "possibleDialogueLogic: 最终建议数量=${suggestions.size}")
            Result.success(suggestions)

        } catch (e: Exception) {
            Log.e(TAG, "possibleDialogueLogic: 异常", e)
            AppLogger.e(TAG, "获取房间可能对话失败", e)
            Result.failure(e)
        }
    }

    /**
     * 获取用于上下文组装的有效对话内容
     * - roleId=999（Mark）：优先使用 summary_content
     * - 其他角色：长度超过500则使用 summary_content，否则使用 system_dialogue
     * - summary_content 为空时回退到 system_dialogue
     * 逻辑对齐 RoomAIService.getEffectiveDialogue()
     */
    private fun getEffectiveDialogue(entity: RoomDialogueHistoryEntity): String? {
        val dialogue = entity.systemDialogue ?: return null
        return if (entity.roleId == "999") {
            entity.summaryContent?.takeIf { it.isNotBlank() } ?: dialogue
        } else if (dialogue.length > 500) {
            entity.summaryContent?.takeIf { it.isNotBlank() } ?: dialogue
        } else {
            dialogue
        }
    }

    /**
     * 构建用于请求 AI 的 system 和 user 提示词
     * 使用 summary_content 构造的上下文摘要
     */
    private fun buildPossibleDialoguePrompt(
        contextSummary: String,
        userName: String?,
        roomName: String?,
        dialogueScene: String? = null
    ): Map<String, String> {
        val safeUserName = userName ?: "用户"
        val safeRoomName = roomName ?: "聊天室"

        val sceneSettingPart = if (!dialogueScene.isNullOrBlank()) {
            "房间设定：$dialogueScene\n"
        } else {
            ""
        }

        val systemContent = """
你是一个优秀的小说对话生成助手。
${sceneSettingPart}根据给定的群聊对话摘要，生成$safeUserName 可能的三种回复，适当克制表达不要人机感，体现角色张力和性格。
格式有逗号、句号等标点符号，场景用括号（）包裹，台词不用处理，根据情景判定，允许只有场景描述，也允许只有台词，心理活动放在场景描述中，不必按照固定格式“(场景描述)台词”。
对话摘要来自于"$safeRoomName"中的群聊记录。
	三条回复分别代表$safeUserName 的三种不同行为倾向，各有明确的风格定位：
	1. 第一条（进取型）：正面或侧面感慨上文中的不妥之处、局势变化或潜在机会，思考接下来做什么对自己最有利，带有策略性和主动性。
	2. 第二条（本色型）：贴合$safeUserName 的性格特点和偏好风格，表达内心真实想法和期望，展现角色本色。
	3. 第三条（稳健型）：风格稳重保守，优先考虑风险规避和局势稳定，不冒进、不激进。
	要求：
1. 回复内容要贴合当前群聊的对话氛围${if (!dialogueScene.isNullOrBlank()) "和房间设定" else ""}。
2. 生成的对话必须基于给定的群聊对话摘要。
3. 回复必须是$safeUserName 的视角。
4. 以 1. 2. 3. 编号输出三个回复，严格对应上述三种风格。
5. 不要输出任何其他解释说明。
        """.trimIndent()

        val userContent = "群聊对话摘要：\n$contextSummary"

        return mapOf(
            "systemContent" to systemContent,
            "userContent" to userContent
        )
    }

    /**
     * 调用 DeepSeek 服务生成用户建议
     */
    private suspend fun callDeepSeekForSuggestions(
        userId: String,
        systemContent: String,
        userContent: String
    ): String {
        Log.d(TAG, "callDeepSeekForSuggestions: 开始, userId=$userId")

        // 调用 DeepSeek（使用本地启用的文本模型）
        val endpoint = llmConfigResolver.resolveText(userId)
        val response = deepSeekService.getModelResponse(
            systemContent = systemContent,
            userContent = userContent,
            length = 800,
            endpoint = endpoint,
            hisChat = emptyList(),
            chatModel = "3",
            roleName = "",
            userName = "",
            compulsorySettings = "",
            params = emptyMap()
        )

        return if (response.success) {
            val content = response.content?.trim() ?: ""
            Log.d(TAG, "callDeepSeekForSuggestions: DeepSeek调用成功, 响应长度=${content.length}")
            content
        } else {
            Log.e(TAG, "callDeepSeekForSuggestions: DeepSeek调用失败, errorMsg=${response.errorMessage}")
            "SystemError: ${response.errorMessage}"
        }
    }

    /**
     * 处理 AI 输出的原始文本，清理格式
     */
    private fun processDialogueOutput(output: String, userName: String): String {
        if (output.isEmpty()) return output

        var result = output

        // 移除 <think> 标签内容
        result = Regex("(?s)<think>.*?</think>").replace(result, "")

        // 替换引号等
        result = result
            .replace("\"", "")
            .replace("”", "") // "
            .replace("$userName：", "")
            .replace("$userName:", "")
            .replace("、", "，") // 、 -> ，

        // 合并多余空白
        result = Regex("\\s+").replace(result, " ")

        return result.trim()
    }

    /**
     * 按编号前缀分割建议文本（如 "1. xxx 2. xxx 3. xxx"）
     */
    private fun splitByNumberedPrefix(inputText: String?): List<String> {
        if (inputText.isNullOrBlank()) return emptyList()

        val text = inputText.trim()

        // 模式：数字 + 分隔符 + 内容，直到下一个数字前缀或结束
        val pattern = Regex("""(\d+)[、.，]\s*(.*?)(?=\s*\d+[、.，]\s*|$)""", RegexOption.DOT_MATCHES_ALL)
        val matches = pattern.findAll(text)
        val suggestions = matches.mapNotNull { matchResult ->
            val content = matchResult.groupValues[2].trim()
            if (content.isNotEmpty()) content else null
        }.toList()

        if (suggestions.isNotEmpty()) return suggestions

        // 备选方案：按行分割
        return text.lines().map { it.trim() }.filter { it.isNotEmpty() }
    }
}
