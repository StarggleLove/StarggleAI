// services/CharacterHistoryService.kt
package com.ai.stargglechat.services

import com.ai.stargglechat.config.AppLogger
import com.ai.stargglechat.data.repository.RoleCardRepository
import com.ai.stargglechat.data.repository.UserDialogueHistoryRepository
import com.ai.stargglechat.data.util.DataTool
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStream
import java.io.InputStreamReader

/**
 * chatScree个人聊天1v1的聊天记录导入导出服务
 */
class CharacterHistoryService(
    private val roleCardRepository: RoleCardRepository,
    private val dialogueHistoryRepository: UserDialogueHistoryRepository
) {

    companion object {
        private const val TAG = "CharacterHistoryService"
        private const val MAX_IMPORT_COUNT = 1000
    }

    /**
     * 导出聊天记录的 JSON 字符串
     * 对应 Python: POST /exportDialogueHistory
     */
    suspend fun exportDialogueHistory(
        roleId: String,
        userId: String,
        sceneId: String
    ): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            // 1. 验证角色存在且属于用户
            val role = roleCardRepository.getByRoleId(roleId)
                ?: throw NoSuchElementException("角色不存在")
            if (role.userId != userId) throw SecurityException("无权访问该角色")

            // 2. 获取导出数据（userPerception 和对话列表）
            val (userPerception, dialogues) = dialogueHistoryRepository.getDialogueHistoryForExport(
                roleId, userId, sceneId
            )

            // 3. 构建 JSON
            val json = JSONObject().apply {
                put("userPerception", userPerception ?: "")
                put("userDialogueHistory", JSONArray().apply {
                    for (dialogue in dialogues) {
                        put(JSONObject().apply {
                            put("systemDialogue", dialogue["systemDialogue"] ?: "")
                            put("userDialogue", dialogue["userDialogue"] ?: "")
                        })
                    }
                })
            }
            json.toString(2) // 格式化输出
        }.onFailure { e ->
            if (e is CancellationException) throw e
            AppLogger.e(TAG, "导出聊天记录失败: roleId=$roleId, userId=$userId, sceneId=$sceneId", e)
        }
    }

    /**
     * 导入聊天记录（从 JSON 字符串）
     * 对应 Python: POST /importDialogueHistory
     * @param roleId 角色ID
     * @param userId 用户ID
     * @param sceneId 场景ID
     * @param jsonContent 要导入的 JSON 字符串
     * @return 导入结果 Map，包含 userPerceptionUpdated, dialoguesImported, dialoguesTotal
     */
    suspend fun importDialogueHistory(
        roleId: String,
        userId: String,
        sceneId: String,
        jsonContent: String
    ): Result<Map<String, Any>> = withContext(Dispatchers.IO) {
        runCatching {
            // 1. 验证角色存在且属于用户
            val role = roleCardRepository.getByRoleId(roleId)
                ?: throw NoSuchElementException("角色不存在")
            if (role.userId != userId) throw SecurityException("无权操作该角色")

            // 2. 解析 JSON
            val importData = try {
                JSONObject(jsonContent)
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                AppLogger.e(TAG, "JSON格式错误: ${e.message}")
                throw IllegalArgumentException("JSON格式错误: ${e.message}")
            }

            // 3. 验证结构
            val userPerception = importData.optString("userPerception", "")
            val dialoguesArray = importData.optJSONArray("userDialogueHistory")
                ?: throw IllegalArgumentException("数据格式不正确：缺少 userDialogueHistory")

            // 限制数量
            if (dialoguesArray.length() > MAX_IMPORT_COUNT) {
                throw IllegalArgumentException("导入对话数量过多（最多${MAX_IMPORT_COUNT}条）")
            }

            // 4. 转换为 List<Map<String, String>>
            val dialogues = mutableListOf<Map<String, String>>()
            for (i in 0 until dialoguesArray.length()) {
                val obj = dialoguesArray.getJSONObject(i)
                dialogues.add(mapOf(
                    "systemDialogue" to obj.optString("systemDialogue", ""),
                    "userDialogue" to obj.optString("userDialogue", "")
                ))
            }

            // 5. 调用 Repository 导入
            val result = dialogueHistoryRepository.importDialogueHistory(
                roleId = roleId,
                userId = userId,
                sceneId = sceneId,
                userPerception = userPerception,
                dialogues = dialogues
            )

            // 统一转换为驼峰键后返回
            DataTool.toCamelKeys(result) as Map<String, Any>
        }.onFailure { e ->
            if (e is CancellationException) throw e
            AppLogger.e(TAG, "导入聊天记录失败: roleId=$roleId, userId=$userId, sceneId=$sceneId", e)
        }
    }

    /**
     * 导入聊天记录（从文件输入流）
     * 方便从文件选择器读取
     */
    suspend fun importDialogueHistoryFromStream(
        roleId: String,
        userId: String,
        sceneId: String,
        inputStream: InputStream
    ): Result<Map<String, Any>> = withContext(Dispatchers.IO) {
        runCatching {
            val content = BufferedReader(InputStreamReader(inputStream)).use { it.readText() }
            importDialogueHistory(roleId, userId, sceneId, content).getOrThrow()
        }.onFailure { e ->
            if (e is CancellationException) throw e
            AppLogger.e(TAG, "从文件流导入聊天记录失败: roleId=$roleId, userId=$userId, sceneId=$sceneId", e)
        }
    }
}