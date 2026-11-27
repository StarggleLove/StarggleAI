// services/UserPossibleDialogueService.kt
package com.ai.stargglechat.services

import com.ai.stargglechat.data.util.SnowflakeIdGenerator
import android.util.Log
import com.ai.stargglechat.config.AppLogger
import com.ai.stargglechat.data.local.entity.UserPossibleDialogueEntity
import com.ai.stargglechat.data.repository.*
import com.ai.stargglechat.data.util.DataTool
import com.ai.stargglechat.network.llm.LlmConfigResolver
import com.ai.stargglechat.network.service.DeepSeekService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 通过大模型返回建议用户回复选项。
 */
class UserPossibleDialogueService(
    private val userPossibleDialogueRepository: UserPossibleDialogueRepository,
    private val userDialogueHistoryRepository: UserDialogueHistoryRepository,
    private val roleCardRepository: RoleCardRepository,
    private val userInfoRepository: UserInfoRepository,
    private val deepSeekService: DeepSeekService,
    private val llmConfigResolver: LlmConfigResolver
) {
    private val snowflakeIdGenerator = SnowflakeIdGenerator(datacenterId = 0, workerId = 0)
    companion object {
        private const val TAG = "UserPossibleDialogueService"
        private const val TIMEOUT_MINUTES = 1
    }

    /**
     * 获取 AI 生成的用户建议回复（首次获取）
     */
    suspend fun getPossibleDialogues(
        userId: String,
        roleId: String,
        historyId: String
    ): Result<List<String>> {
        return possibleDialogueLogic(userId, roleId, historyId, flag = null)
    }

    /**
     * 换一批建议回复
     */
    suspend fun refreshPossibleDialogues(
        userId: String,
        roleId: String,
        historyId: String
    ): Result<List<String>> {
        return possibleDialogueLogic(userId, roleId, historyId, flag = "1")
    }

    // ---------- 核心逻辑 ----------
    private suspend fun possibleDialogueLogic(
        userId: String,
        roleId: String,
        historyId: String,
        flag: String?
    ): Result<List<String>> = withContext(Dispatchers.IO) {
        try {
            Log.d(TAG, "possibleDialogueLogic: 开始, userId=$userId, roleId=$roleId, historyId=$historyId, flag=$flag")

            // 1. 获取角色卡
            val roleCard = roleCardRepository.getByRoleId(roleId)
            if (roleCard == null) {
                Log.e(TAG, "possibleDialogueLogic: 角色不存在, roleId=$roleId")
                return@withContext Result.failure(Exception("角色不存在"))
            }
            Log.d(TAG, "possibleDialogueLogic: 获取角色卡成功, roleName=${roleCard.roleName}")

            // 2. 获取用户信息
            val userInfo = userInfoRepository.getByUserId(userId)
            if (userInfo == null) {
                Log.e(TAG, "possibleDialogueLogic: 用户不存在, userId=$userId")
                return@withContext Result.failure(Exception("用户不存在"))
            }
            Log.d(TAG, "possibleDialogueLogic: 获取用户信息成功, userName=${userInfo.userName}")

            // 3. 获取最近的系统回复（作为 AI 的回复上下文）
            val recentDialogue = userDialogueHistoryRepository.getById(historyId)
            val systemDialogue = recentDialogue?.systemDialogue
            if (systemDialogue.isNullOrBlank()) {
                Log.e(TAG, "possibleDialogueLogic: 获取角色对话失败, historyId=$historyId, recentDialogue=$recentDialogue")
                return@withContext Result.failure(Exception("获取角色对话失败"))
            }
            // 需要一个有效的 historyId 创建 UserPossibleDialogue
            val actualHistoryId = recentDialogue.historyId
            Log.d(TAG, "possibleDialogueLogic: 获取对话成功, historyId=$actualHistoryId, systemDialogue长度=${systemDialogue.length}")

            // 4. 查询现有的可能对话记录
            val existingDialogue = userPossibleDialogueRepository.getLatestByRoleAndUser(roleId, userId)
            Log.d(TAG, "possibleDialogueLogic: 查询已有记录, existingDialogue=${if (existingDialogue != null) "存在, reFlag=${existingDialogue.reFlag}, userDialogue是否为空=${existingDialogue.userDialogue.isNullOrBlank()}" else "不存在"}")

            var outputMsg = ""
            var shouldGenerate = false

            if (existingDialogue != null) {
                val isTimeout = userPossibleDialogueRepository.checkTimeout(
                    existingDialogue.userPossibleDialogueId, TIMEOUT_MINUTES
                )
                Log.d(TAG, "possibleDialogueLogic: 已有记录, isTimeout=$isTimeout, reFlag=${existingDialogue.reFlag}, userDialogue是否为空=${existingDialogue.userDialogue.isNullOrBlank()}")
                // 正在生成且未超时
                if ((existingDialogue.userDialogue.isNullOrBlank() || existingDialogue.reFlag == "1") && !isTimeout) {
                    Log.w(TAG, "possibleDialogueLogic: 正在生成中且未超时，返回等待提示")
                    return@withContext Result.failure(Exception("正在生成用户建议回复，请稍等！"))
                } else {
                    if (flag == "1" || (isTimeout && existingDialogue.reFlag == "1")) {
                        // 标记为生成中并触发重新生成
                        Log.d(TAG, "possibleDialogueLogic: 触发重新生成, flag=$flag, isTimeout=$isTimeout, reFlag=${existingDialogue.reFlag}")
                        userPossibleDialogueRepository.update(
                            existingDialogue.copy(reFlag = "1", updatedAt = System.currentTimeMillis())
                        )
                        shouldGenerate = true
                    } else {
                        // 直接使用已有建议
                        Log.d(TAG, "possibleDialogueLogic: 使用已有建议，跳过生成")
                        outputMsg = existingDialogue.userDialogue ?: ""
                        shouldGenerate = false
                    }
                }
            } else {
                // 创建新记录并生成
                Log.d(TAG, "possibleDialogueLogic: 无已有记录，创建新记录并触发生成")
                val newDialogue = UserPossibleDialogueEntity(
                    userPossibleDialogueId = snowflakeIdGenerator.nextIdString(),
                    historyId = actualHistoryId,
                    roleId = roleId,
                    userId = userId,
                    systemDialogue = systemDialogue,
                    reFlag = "1"
                )
                userPossibleDialogueRepository.create(newDialogue)
                shouldGenerate = true
            }

            Log.d(TAG, "possibleDialogueLogic: shouldGenerate=$shouldGenerate")

            if (shouldGenerate) {
                // 构建 prompt
                val params = buildPossibleDialoguePrompt(systemDialogue, userInfo.userName, roleCard.roleName)
                val systemContent = params["systemContent"] ?: ""
                val userContent = params["userContent"] ?: ""
                Log.d(TAG, "possibleDialogueLogic: 准备调用DeepSeek, systemContent长度=${systemContent.length}, userContent长度=${userContent.length}")

                // 调用 DeepSeek
                val rawResponse = callDeepSeekForSuggestions(userId, systemContent, userContent)
                Log.d(TAG, "possibleDialogueLogic: DeepSeek响应, rawResponse长度=${rawResponse.length}, 是否SystemError=${rawResponse.startsWith("SystemError")}")
                if (rawResponse.startsWith("SystemError")) {
                    AppLogger.e(TAG, "AI 调用失败: $rawResponse")
                    return@withContext Result.failure(Exception(rawResponse))
                }

                // 处理输出
                outputMsg = processDialogueOutput(
                    rawResponse,
                    userInfo.userName ?: "",
                    roleCard.roleName
                )
                Log.d(TAG, "possibleDialogueLogic: 处理后的建议内容, outputMsg长度=${outputMsg.length}")

                // 更新或创建记录（设置 userDialogue 和 reFlag = 0）
                val finalDialogue = if (existingDialogue != null) {
                    existingDialogue.copy(
                        userDialogue = outputMsg,
                        reFlag = "0",
                        updatedAt = System.currentTimeMillis()
                    )
                } else {
                    val created = userPossibleDialogueRepository.getLatestByRoleAndUser(roleId, userId)
                    if (created != null) {
                        created.copy(
                            userDialogue = outputMsg,
                            reFlag = "0",
                            updatedAt = System.currentTimeMillis()
                        )
                    } else {
                        UserPossibleDialogueEntity(
                            userPossibleDialogueId = snowflakeIdGenerator.nextIdString(),
                            historyId = actualHistoryId,
                            roleId = roleId,
                            userId = userId,
                            systemDialogue = systemDialogue,
                            userDialogue = outputMsg,
                            reFlag = "0"
                        )
                    }
                }
                userPossibleDialogueRepository.update(finalDialogue)
                Log.d(TAG, "possibleDialogueLogic: 建议已更新到数据库, reFlag=0")
            }

            // 分割建议列表
            val suggestions = UserPossibleDialogueRepository.splitByNumberedPrefix(outputMsg)
                .ifEmpty { listOf(outputMsg) } // 万一没有分割成功，使用整段
            Log.d(TAG, "possibleDialogueLogic: 最终建议数量=${suggestions.size}, 内容=$suggestions")
            Result.success(suggestions)

        } catch (e: Exception) {
            Log.e(TAG, "possibleDialogueLogic: 异常", e)
            AppLogger.e(TAG, "获取可能对话失败", e)
            Result.failure(e)
        }
    }

    /**
     * 构建用于请求 DeepSeek 的 system 和 user 提示词
     * 对应 Python 的 user_possible_dialogue 工具函数
     */
    private fun buildPossibleDialoguePrompt(
        systemDialogue: String,
        userName: String?,
        roleName: String?
    ): Map<String, String> {
        val safeUserName = userName ?: "用户"
        val safeRoleName = roleName ?: "角色"

        val systemContent = """
你是一个优秀的小说对话生成助手。
根据给定的群聊对话摘要，生成$safeUserName 可能的三种回复，适当克制表达不要人机感，体现角色张力和性格。
格式有逗号、句号等标点符号，场景用括号（）包裹，台词不用处理，根据情景判定，允许只有场景描述，也允许只有台词，心理活动放在场景描述中，不必按照固定格式“(场景描述)台词”。
对话情节来自于${safeRoleName}的回复。
	三条回复分别代表$safeUserName 的三种不同行为倾向，各有明确的风格定位：
	1. 第一条（进取型）：正面或侧面感慨上文中的不妥之处、局势变化或潜在机会，思考接下来做什么对自己最有利，带有策略性和主动性。
	2. 第二条（本色型）：贴合$safeUserName 的性格特点和偏好风格，表达内心真实想法和期望，展现角色本色。
	3. 第三条（稳健型）：风格稳重保守，优先考虑风险规避和局势稳定，不冒进、不激进。
	要求：
1. 回复内容要贴合当前群聊的对话氛围。
2. 生成的对话必须基于给定的群聊对话摘要。
3. 回复必须是$safeUserName 的视角。
4. 以 1. 2. 3. 编号输出三个回复，严格对应上述三种风格。
5. 不要输出任何其他解释说明。
        """.trimIndent()

        val userContent = "对话情节：$systemDialogue"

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
        Log.d(TAG, "callDeepSeekForSuggestions: 开始调用DeepSeek API, model=${endpoint.modelName}, systemContent长度=${systemContent.length}, userContent长度=${userContent.length}")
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

        val result = if (response.success) {
            val content = response.content?.trim() ?: ""
            Log.d(TAG, "callDeepSeekForSuggestions: DeepSeek调用成功, 响应长度=${content.length}")
            content
        } else {
            Log.e(TAG, "callDeepSeekForSuggestions: DeepSeek调用失败, errorMsg=${response.errorMessage}")
            "SystemError: ${response.errorMessage}"
        }
        Log.d(TAG, "callDeepSeekForSuggestions: 返回结果, 是否SystemError=${result.startsWith("SystemError")}, 内容长度=${result.length}")
        return result
    }

    /**
     * 处理 AI 输出的原始文本，清理格式
     * 对应 Python 的 process_dialogue_output
     */
    private fun processDialogueOutput(output: String, userName: String, roleName: String): String {
        if (output.isEmpty()) return output

        var result = output

        // 移除 <think> 标签内容
        result = Regex("(?s)<think>.*?</think>").replace(result, "")

        // 检查是否需要精细处理空白（角色名包含“小说”或“故事”且长度>300则跳过）
        var shouldProcessWhitespace = true
        if (roleName.contains("小说") || roleName.contains("故事")) {
            if (result.length > 300) {
                shouldProcessWhitespace = false
            }
        }

        if (shouldProcessWhitespace) {
            // 替换引号等
            result = result
                .replace("\"", "")
                .replace("”", "")
                .replace("$userName：", "")
                .replace("$userName:", "")
                .replace("、", "，")

            // 合并多余空白
            result = Regex("\\s+").replace(result, " ")

            // 合并括号组合替换为逗号
            result = Regex("([)）])\\s*([(（])").replace(result, "，")
        }

        return result.trim()
    }
}