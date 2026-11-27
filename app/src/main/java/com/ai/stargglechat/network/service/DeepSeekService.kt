// network/service/DeepSeekService.kt
package com.ai.stargglechat.network.service

import com.ai.stargglechat.config.AppLogger
import com.ai.stargglechat.config.ServerConfig
import com.ai.stargglechat.data.model.CommonDialogueDTO
import com.ai.stargglechat.data.util.DataTool
import com.ai.stargglechat.data.util.PromptBuilder
import com.ai.stargglechat.network.llm.LlmEndpoint
import com.ai.stargglechat.network.llm.LlmProviderAdapter
import com.ai.stargglechat.network.llm.StarggleGateway
import kotlinx.coroutines.*
import okhttp3.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * 非流式对话服务（本地直连运营商）
 *
 * 模型/运营商/API Key 由 [LlmEndpoint] 提供（来自本地「模型管理」）。
 *
 * chatModel: 0-通用，1-单人聊天，2-群聊，3-建议生成
 * 默认非思考、非流式，用于后台数据处理、摘要提取、建议生成等场景。
 */
class DeepSeekService {

    // =====================================================================
    // 常量
    // =====================================================================

    companion object {
        private const val TAG = "DeepSeekService"

        private const val MAX_REQUEST_LENGTH = 12000
        private const val HISTORY_LENGTH_THRESHOLD = 9000
        private const val DEFAULT_MAX_TOKENS = 3000
        private const val GROUP_CHAT_MAX_TOKENS = 3500

        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()

        private val client = OkHttpClient.Builder()
            .connectTimeout(30, TimeUnit.SECONDS)
            .readTimeout(120, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .build()

        fun isEmpty(value: String?): Boolean =
            value == null || value.isBlank() || value == "undefined"
    }

    // =====================================================================
    // 数据类
    // =====================================================================

    data class ModelResponse(
        val success: Boolean,
        val content: String? = null,
        val errorMessage: String? = null,
        val responseTime: Long = 0L,
        val model: String? = null,
        val tokensUsed: Int? = null
    )

    // =====================================================================
    // 公共入口
    // =====================================================================

    /**
     * 获取模型响应（非流式）
     *
     * @param endpoint 本地启用的模型配置（必填，确保不会漏改回云端路由）
     * @param isThinking 非空时覆盖 endpoint.isThink；空串时使用模型默认思考设置
     */
    suspend fun getModelResponse(
        systemContent: String,
        userContent: String,
        length: Int,
        endpoint: LlmEndpoint,
        hisChat: List<CommonDialogueDTO> = emptyList(),
        chatModel: String = "0",
        roleName: String = "",
        userName: String = "",
        compulsorySettings: String = "",
        isThinking: String = "",
        params: Map<String, Any?> = emptyMap()
    ): ModelResponse {
        val startTime = System.currentTimeMillis()
        // 后台任务默认非思考；只有调用方显式传 "1" 才开启
        val thinkMode = isThinking == "1"
        AppLogger.d(TAG, "模型: ${endpoint.modelName} | 厂商: ${endpoint.provider} | 思考: $thinkMode | chatModel: $chatModel")

        // 1. 构建请求体
        val requestBody = try {
            buildRequest(systemContent, userContent, length, thinkMode,
                hisChat, chatModel, roleName, userName, compulsorySettings, params, endpoint)
        } catch (e: Exception) {
            AppLogger.e(TAG, "构建请求失败", e)
            return ModelResponse(false, errorMessage = "构建请求失败: ${e.message}",
                responseTime = System.currentTimeMillis() - startTime)
        }

        // 2. 请求长度验证
        validateRequestLength(systemContent, userContent)

        // 3. 记录日志
        AppLogger.d(TAG, "模型最大回复长度: ${requestBody.optInt("max_tokens")}")
        AppLogger.d(TAG, "========== 请求报文 ==========")
        AppLogger.d(TAG, requestBody.toString(2))

        // 4. 调用 API（带重试）
        val responseContent = try {
            callApiWithRetry(requestBody, endpoint)
        } catch (e: Exception) {
            AppLogger.e(TAG, "调用模型API失败", e)
            return ModelResponse(false, errorMessage = "Failed to call Model API: ${e.message}",
                responseTime = System.currentTimeMillis() - startTime)
        }

        // 5. 记录响应日志
        val responseTime = System.currentTimeMillis() - startTime
        AppLogger.d(TAG, "========== 响应报文 (耗时: ${responseTime}ms) ==========")
        AppLogger.d(TAG, responseContent)

        // 6. 解析响应
        return parseResponse(responseContent, responseTime)
    }

    // =====================================================================
    // 参数验证
    // =====================================================================

    private fun validateRequestLength(systemContent: String, userContent: String) {
        val total = systemContent.length + userContent.length
        if (total > MAX_REQUEST_LENGTH)
            throw IllegalArgumentException("请求报文过长，禁止访问。报文长度：$total")
    }

    // =====================================================================
    // 请求体构建
    // =====================================================================

    private fun buildRequest(
        systemContent: String,
        userContent: String,
        length: Int,
        isThink: Boolean,
        hisChat: List<CommonDialogueDTO>,
        chatModel: String,
        roleName: String,
        userName: String,
        compulsorySettings: String,
        params: Map<String, Any?>,
        endpoint: LlmEndpoint
    ): JSONObject {
        val json = JSONObject()
        json.put("model", endpoint.modelName)
        json.put("messages", buildMessages(systemContent, userContent, hisChat,
            chatModel, roleName, userName, compulsorySettings, endpoint.modelName))
        json.put("stream", false)
        val maxTokens = calculateMaxTokens(length, systemContent, params)
        json.put("max_tokens", maxTokens)

        // 按厂商写思考/采样参数；不认识的厂商只保留通用采样参数
        when (endpoint.provider) {
            CallModelStreamService.Provider.CLAUDE -> {
                if (!isThink) json.put("temperature", 0.9)
                if (isThink) {
                    json.put("thinking", JSONObject().apply {
                        put("type", "enabled")
                        // budget_tokens 必须小于 max_tokens，否则 Claude 直接 400
                        put("budget_tokens", minOf(10000, (maxTokens - 512).coerceAtLeast(512)))
                    })
                }
            }
            CallModelStreamService.Provider.DEEPSEEK -> {
                json.put("temperature", 0.9)
                json.put("thinking", JSONObject().apply {
                    put("type", if (isThink) "enabled" else "disabled")
                })
            }
            CallModelStreamService.Provider.OPENROUTER -> {
                json.put("temperature", 0.9)
                if (isThink) {
                    json.put("reasoning", JSONObject().put("enabled", true))
                }
            }
            CallModelStreamService.Provider.GROK -> {
                json.put("temperature", 0.9)
                if (isThink) json.put("reasoning_effort", "high")
            }
            CallModelStreamService.Provider.QWEN -> {
                json.put("temperature", 0.9)
                json.put("enable_thinking", isThink)
                json.put("chat_template_kwargs", JSONObject().put("enable_thinking", isThink))
            }
            CallModelStreamService.Provider.MIMO -> {
                // MiMo 默认内部推理：不显式禁用时，max_tokens 会被 reasoning_content 吃掉，
                // 非思考任务拿不到正文/JSON。
                json.put("temperature", 0.9)
                json.put("presence_penalty", 0.1)
                json.put("thinking", JSONObject().put("type", if (isThink) "enabled" else "disabled"))
            }
            else -> {
                json.put("temperature", 0.9)
                json.put("presence_penalty", 0.1)
            }
        }

        return json
    }

    // =====================================================================
    // 消息构建
    // =====================================================================

    private fun buildMessages(
        systemContent: String,
        userContent: String,
        hisChat: List<CommonDialogueDTO>,
        chatModel: String,
        roleName: String,
        userName: String,
        compulsorySettings: String,
        modelName: String
    ): JSONArray {
        val messages = JSONArray()
        val systemRole = "system"

        // 系统消息
        if (!isEmpty(systemContent)) {
            val processed = DataTool.setUserAndChar(systemContent, userName, roleName) ?: systemContent
            messages.put(JSONObject().apply {
                put("role", systemRole)
                put("content", processed)
            })
        }

        // 会话层顶部提示词
        if (chatModel == "1" || chatModel == "2") {
            val topPrompt = PromptBuilder.setTopMessage("", modelName, chatModel)
            if (!isEmpty(topPrompt)) {
                messages.put(JSONObject().apply {
                    put("role", "user")
                    put("content", topPrompt)
                })
            }
        }

        // 历史聊天记录
        if (hisChat.isNotEmpty()) {
            addHistoryMessages(messages, hisChat, userName, roleName, chatModel)
        }

        // 用户当前消息
        var finalUserContent = DataTool.setUserAndChar(userContent, userName, roleName) ?: userContent
        if (chatModel == "1") {
            var suffix = compulsorySettings
            if (suffix.isNotBlank()) {
                suffix = "\n\n$suffix"
            }
            finalUserContent = "$finalUserContent\n\n$suffix"
            finalUserContent = finalUserContent.replace(")(", "，")
                .replace("）（", "，")
                .replace(")（", "，")
                .replace("）(", "，")
                .replace(""", "「")
                .replace(""", "」")
                .replace(Regex("」[\\r\\n]*「"), "」\n「")
        }
        messages.put(JSONObject().apply {
            put("role", "user")
            put("content", finalUserContent)
        })

        return messages
    }

    private fun addHistoryMessages(
        messages: JSONArray,
        hisChat: List<CommonDialogueDTO>,
        userName: String,
        roleName: String,
        chatModel: String
    ) {
        val checkLength = StringBuilder()
        for (chat in hisChat) {
            if (!isEmpty(chat.userDialogue)) {
                var p = DataTool.setUserAndChar(chat.userDialogue, userName, roleName) ?: chat.userDialogue
                if (chatModel == "1") p = normalizeParens(p)
                messages.put(JSONObject().apply {
                    put("role", "user")
                    put("content", p)
                })
                checkLength.append(p)
            }
            if (!isEmpty(chat.systemDialogue)) {
                var p = DataTool.setUserAndChar(chat.systemDialogue, userName, roleName) ?: chat.systemDialogue
                if (chatModel == "1") p = normalizeParens(p)
                messages.put(JSONObject().apply {
                    put("role", "assistant")
                    put("content", p)
                })
                checkLength.append(p)
            }
        }
        optimizeHistoryLength(messages, checkLength.toString(), "")
    }

    private fun optimizeHistoryLength(messages: JSONArray, checkLength: String, systemContent: String) {
        var total = checkLength.length + systemContent.length
        if (messages.length() > 1) {
            total += messages.getJSONObject(1).optString("content", "").length
        }
        AppLogger.d(TAG, "请求字数：$total")

        if (messages.length() > 7 && total > HISTORY_LENGTH_THRESHOLD) {
            val removeCount = minOf(4, messages.length() - 2)
            for (i in 0 until removeCount) {
                if (messages.length() > 2) messages.remove(2)
            }
        }
    }

    private fun normalizeParens(s: String?): String =
        s?.replace("（", "<")?.replace("）", ">")
            ?.replace("(", "<")?.replace(")", ">") ?: ""

    private fun calculateMaxTokens(length: Int, systemContent: String, params: Map<String, Any?>): Int {
        if (length > 100) return length
        val end = params["replyLengthEnd"] as? String
        if (!end.isNullOrBlank() && end.toIntOrNull() != null) return end.toInt()
        return if ("多人角色扮演" in systemContent) GROUP_CHAT_MAX_TOKENS else DEFAULT_MAX_TOKENS
    }

    // =====================================================================
    // HTTP 调用
    // =====================================================================

    private suspend fun callApiWithRetry(
        requestBody: JSONObject,
        endpoint: LlmEndpoint,
        maxRetries: Int = 3
    ): String {
        var lastException: Exception? = null
        repeat(maxRetries) { attempt ->
            try {
                return callRemoteModel(requestBody, endpoint)
            } catch (e: IOException) {
                AppLogger.e(TAG, "尝试第 ${attempt + 1} 次失败", e)
                lastException = e
                if (attempt < maxRetries - 1) delay(1000L * (attempt + 1))
            }
        }
        throw lastException ?: IOException("未知错误")
    }

    private suspend fun callRemoteModel(requestBody: JSONObject, endpoint: LlmEndpoint): String {
        val url = LlmProviderAdapter.completionsUrl(endpoint)
        val headersBuilder = Headers.Builder()
            .add("Content-Type", "application/json")
            .add("Cache-Control", "no-store")
        LlmProviderAdapter.bearerToken(endpoint)?.let {
            headersBuilder.add("Authorization", "Bearer $it")
        }
        // online 开关：本服务是 async13 通道，联网模式必须带 purpose 头，
        // 否则网关会把通用后台对话路由到主模型（单机模式 no-op）
        StarggleGateway.applyGatewayHeaders(
            headersBuilder, endpoint,
            purpose = ServerConfig.AsyncPurpose.GENERIC_CHAT,
            forceJsonFormat = false
        )
        val headers = headersBuilder.build()

        return withContext(Dispatchers.IO) {
            val request = Request.Builder()
                .url(url)
                .post(requestBody.toString().toRequestBody(JSON_MEDIA_TYPE))
                .headers(headers)
                .build()
            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    val errBody = response.body?.string() ?: ""
                    throw IOException("远程调用失败: ${response.code} ${response.message} — $errBody")
                }
                response.body!!.string()
            }
        }
    }

    // =====================================================================
    // 响应解析
    // =====================================================================

    private fun parseResponse(responseContent: String, responseTime: Long): ModelResponse {
        return try {
            val data = JSONObject(responseContent)

            // 内容过滤检测
            if (isContentFiltered(data)) {
                return ModelResponse(false, errorMessage = "内容被第三方模型过滤",
                    responseTime = responseTime)
            }

            // OpenAI 兼容格式：choices[0].message.content
            if (data.has("choices")) {
                return parseOpenAIResponse(data, responseTime)
            }

            // Ollama 格式：message.content
            if (data.has("message")) {
                return parseOllamaResponse(data, responseTime)
            }

            // 兜底：response / content 字段
            val content = data.optString("response", "").ifBlank {
                data.optString("content", "")
            }
            ModelResponse(
                success = true,
                content = content.ifBlank { responseContent }.trim(),
                responseTime = responseTime
            )
        } catch (e: Exception) {
            AppLogger.e(TAG, "解析响应失败，将原始内容作为回复", e)
            ModelResponse(
                success = true,
                content = responseContent.trim(),
                responseTime = responseTime
            )
        }
    }

    private fun parseOpenAIResponse(data: JSONObject, responseTime: Long): ModelResponse {
        val choices = data.getJSONArray("choices")
        if (choices.length() == 0) {
            return ModelResponse(false, errorMessage = "响应无有效选项", responseTime = responseTime)
        }
        val choice = choices.getJSONObject(0)
        val message = choice.optJSONObject("message")
        val content = if (message != null) {
            message.optString("content", "")
        } else {
            choice.optString("text", "")
        }
        // 推理模型可能在 max_tokens 不足时将所有 token 消耗在 reasoning_content 上
        val effectiveContent = if (content.isNotBlank()) {
            content
        } else {
            val reasoning = message?.optString("reasoning_content", "")?.takeIf { it.isNotBlank() }
                ?: message?.optString("reasoning", "")?.takeIf { it.isNotBlank() }
            if (!reasoning.isNullOrBlank()) {
                AppLogger.w(TAG, "content 为空，降级使用 reasoning_content (${reasoning.length} 字符)")
                reasoning
            } else {
                ""
            }
        }
        val usage = data.optJSONObject("usage")
        val tokensUsed = usage?.optInt("total_tokens")
        return ModelResponse(
            success = true,
            content = effectiveContent.trim(),
            tokensUsed = tokensUsed,
            model = data.optString("model", "").takeIf { it.isNotBlank() },
            responseTime = responseTime
        )
    }

    private fun parseOllamaResponse(data: JSONObject, responseTime: Long): ModelResponse {
        val message = data.optJSONObject("message")
        val content = message?.optString("content", "") ?: ""
        return ModelResponse(
            success = true,
            content = content.trim(),
            responseTime = responseTime
        )
    }

    // =====================================================================
    // 内容过滤检测
    // =====================================================================

    private fun isContentFiltered(data: JSONObject): Boolean {
        val choices = data.optJSONArray("choices")
        if (choices != null && choices.length() > 0) {
            val choice = choices.getJSONObject(0)
            if (choice.optString("finish_reason") == "content_filter") return true
            if (choice.optString("native_finish_reason") == "PROHIBITED_CONTENT") return true
        }
        return false
    }
}
