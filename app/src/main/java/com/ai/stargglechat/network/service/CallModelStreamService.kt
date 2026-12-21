// network/service/CallModelStreamService.kt
package com.ai.stargglechat.network.service

import com.ai.stargglechat.config.AppLogger
import com.ai.stargglechat.data.util.DataTool
import com.ai.stargglechat.data.util.PromptBuilder
import com.ai.stargglechat.network.llm.LlmEndpoint
import com.ai.stargglechat.network.llm.LlmProviderAdapter
import com.ai.stargglechat.network.llm.StarggleGateway
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import okhttp3.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * 多厂商流式对话服务
 *
 * 支持厂商及其思考模式：
 * ┌─────────────────┬──────────────────────────────────────────────────┐
 * │ 厂商             │ 思考字段                                          │
 * ├─────────────────┼──────────────────────────────────────────────────┤
 * │ Claude          │ delta.type=thinking_delta → delta.thinking        │
 * │ GPT / 兼容 OAI  │ delta.content（无独立思考字段）                    │
 * │ DeepSeek        │ delta.reasoning_content（思考）/ delta.content     │
 * │ Grok            │ delta.reasoning_content（思考）/ delta.content     │
 * │ Gemini (OAI 层) │ delta.content（原生 Gemini 走独立分支）             │
 * │ Qwen / 本地     │ delta.reasoning_content 或 chat_template_kwargs   │
 * │ OpenRouter      │ 请求通过 reasoning.enabled 控制；响应为 OAI 兼容格式 │
 * └─────────────────┴──────────────────────────────────────────────────┘
 * chatModel:0-通用非思考模式，用于后台数据处理存储，不做特殊结构处理。1-单人聊天，正常流式处理。2-群聊，暂时只对deepseek做强制json输出处理
 */
class CallModelStreamService {

    // =====================================================================
    // 厂商识别
    // =====================================================================

    /** 厂商枚举，用于分支请求构建与响应解析 */
    enum class Provider {
        CLAUDE,         // Anthropic Claude
        GPT,            // OpenAI GPT 系列
        DEEPSEEK,       // DeepSeek（含 reasoner）
        GROK,           // xAI Grok（含 think 变体）
        GEMINI_NATIVE,  // Google Gemini 原生 REST（generateContent）
        GEMINI_OAI,     // Gemini via OpenAI 兼容层
        QWEN,           // 阿里 Qwen（云端 / vLLM 本地）
        MIMO,           // 小米 MiMo（OAI 兼容，含 reasoning_content）
        LOCAL_OLLAMA,   // Ollama 本地（/api/chat）
        OPENROUTER,     // OpenRouter（API 网关，通过 reasoning 参数控制思考）
        OPENAI_COMPAT,  // 其他 OpenAI 兼容接口（通用兜底）
    }

    /**
     * 保留 private 委托：CallModelStreamServiceTest 通过反射调用此方法锁厂商识别行为。
     */
    private fun detectProvider(modelName: String, url: String): Provider =
        LlmProviderAdapter.detect(modelName, url)

    // =====================================================================
    // 常量
    // =====================================================================

    companion object {
        private const val TAG = "CallModelStream"

        private const val MAX_REQUEST_LENGTH       = 12000
        private const val HISTORY_LENGTH_THRESHOLD = 9000
        private const val DEFAULT_MAX_TOKENS       = 9000
        private const val GROUP_CHAT_MAX_TOKENS    = 9000
        private const val CLAUDE_THINKING_BUDGET   = 10000  // Claude budget_tokens 默认值
        private const val CLAUDE_THINKING_MIN      = 1024   // Anthropic budget_tokens 下限，max_tokens 放不下时降级为普通请求
        private const val GEMINI_THINKING_MIN      = 128    // Gemini thinkingBudget 下限，maxOutputTokens 放不下时降级为普通请求

        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
        const val SHOW_THINKING_CONTENT = "0"   // 返回给调用方思考内容，1是0否
        // Claude / DeepSeek 思考模式首 token 可能超 30s，适当放宽
        private val client = OkHttpClient.Builder()
            .connectTimeout(30,  TimeUnit.SECONDS)
            .readTimeout(120,    TimeUnit.SECONDS)   // 思考模式首包延迟较高
            .writeTimeout(30,    TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .build()

        fun isEmpty(value: String?): Boolean =
            value == null || value.isBlank() || value == "undefined"
    }

    // =====================================================================
    // 公共入口
    // =====================================================================

    /**
     * 流式对话统一入口
     * @return Flow<String>，每次 emit 一段文本增量；错误通过 emit("错误: ...") 输出
     */
    fun getModelResponseStream(
        systemContent: String,
        userContent:   String,
        length:        Int,
        endpoint:      LlmEndpoint,
        inparamSys:    Map<String, Any?>,
        tools:         JSONArray? = null
    ): Flow<String> = flow {

        val chatModel = inparamSys["ChatModel"] as? String
        val provider  = endpoint.provider
        val isThink   = endpoint.isThink
        // chatModel=0冒险/2群聊仍需非流式获取完整json串解析；1单人聊天走 SSE 流式，
        // 由 ChatStreamService 侧的 MainContentStreamExtractor 从原始增量中逐段提取 main_content
        val effectiveStream = endpoint.isStream && chatModel != "0" && chatModel != "2"
        val showThinking = SHOW_THINKING_CONTENT == "1"
        AppLogger.d(TAG, "厂商识别: $provider | 模型: ${endpoint.modelName} | 思考: $isThink | 流式: $effectiveStream")

        // Gemini 原生走独立路径
        if (provider == Provider.GEMINI_NATIVE) {
            emitAll(callGeminiNative(systemContent, userContent, length, endpoint, inparamSys, effectiveStream, showThinking))
            return@flow
        }

        val requestBody = buildRequest(
            systemContent, userContent, length, endpoint.modelName,
            isThink, effectiveStream, provider, inparamSys, tools
        )
        AppLogger.d(TAG, "请求体: $requestBody")

        val response = when (provider) {
            Provider.LOCAL_OLLAMA -> callLocalModelStream(requestBody, endpoint)
            else -> callRemoteModelStream(requestBody, LlmProviderAdapter.completionsUrl(endpoint), endpoint)
        }

        response.use { resp ->
            if (!resp.isSuccessful) {
                val errBody = resp.body?.string() ?: ""
                AppLogger.e(TAG, "请求失败: ${resp.code} ${resp.message}\n$errBody")
                throw IOException("API请求失败: ${resp.code} ${resp.message} — $errBody")
            }
            val body = resp.body ?: throw IOException("响应体为空")
            val source = body.source()
            var lineCount = 0; var emitCount = 0

            while (true) {
                val line = source.readUtf8Line() ?: break
                AppLogger.d(TAG, "RAW LINE: $line")   //原始数据json打印
                lineCount++
                if (line.isBlank() || line.startsWith(": ")) continue
                val chunk = parseStreamChunk(line, provider, isThink, showThinking)
                if (chunk != null) { emitCount++; emit(chunk) }
            }
            AppLogger.d(TAG, "流读取完毕 总行: $lineCount 发送: $emitCount")
        }

    }.catch { e ->
        AppLogger.e(TAG, "流式调用失败", e)
        emit("错误: ${e.message}")
    }

    /**
     * 非流式调用（用于 ReAct Agent 工具调用阶段）
     * 返回完整响应 JSONObject，包含 content 和 tool_calls
     */
    suspend fun callNonStreaming(
        systemContent: String,
        userContent:   String,
        length:        Int,
        endpoint:      LlmEndpoint,
        inparamSys:    Map<String, Any?>,
        tools:         JSONArray? = null
    ): JSONObject {
        val provider  = endpoint.provider
        val isStream  = false // 非流式

        val requestBody = buildRequest(
            systemContent, userContent, length, endpoint.modelName,
            endpoint.isThink, isStream, provider, inparamSys, tools
        )
        AppLogger.d(TAG, "非流式请求体: ${requestBody.toString().take(500)}")

        val chatUrl = LlmProviderAdapter.completionsUrl(endpoint)
        val headersBuilder = Headers.Builder()
            .add("Content-Type", "application/json")
        LlmProviderAdapter.bearerToken(endpoint)?.let {
            headersBuilder.add("Authorization", "Bearer $it")
        }
        // online 开关：追加网关契约头（主路由不带 purpose 头），单机模式 no-op
        StarggleGateway.applyGatewayHeaders(headersBuilder, endpoint, purpose = null, forceJsonFormat = false)
        val headers = headersBuilder.build()
        val request = Request.Builder()
            .url(chatUrl)
            .post(requestBody.toString().toRequestBody(JSON_MEDIA_TYPE))
            .headers(headers)
            .build()

        val response = withContext(Dispatchers.IO) { client.newCall(request).execute() }
        response.use { resp ->
            if (!resp.isSuccessful) {
                val errBody = resp.body?.string() ?: ""
                throw IOException("非流式请求失败: ${resp.code} ${resp.message} — $errBody")
            }
            val body = resp.body?.string() ?: throw IOException("响应体为空")
            AppLogger.d(TAG, "非流式响应: ${body.take(5000)}")
            return JSONObject(body)
        }
    }

    /**
     * 从非流式响应的 choices[0].message 中提取 tool_calls
     * @return JSONArray of tool_calls, 或 null
     */
    fun extractToolCalls(response: JSONObject): JSONArray? {
        return try {
            val choices = response.optJSONArray("choices")
            if (choices == null || choices.length() == 0) return null
            val message = choices.getJSONObject(0).optJSONObject("message")
            message?.optJSONArray("tool_calls")
        } catch (e: Exception) {
            null
        }
    }

    /**
     * 从非流式响应的 choices[0].message 中提取正文 content
     */
    fun extractContent(response: JSONObject): String? {
        return try {
            val choices = response.optJSONArray("choices")
            if (choices == null || choices.length() == 0) return null
            val message = choices.getJSONObject(0).optJSONObject("message")
            message?.optString("content", null)?.takeIf { it.isNotBlank() }
        } catch (e: Exception) {
            null
        }
    }

    // =====================================================================
    // HTTP 请求
    // =====================================================================

    private suspend fun callRemoteModelStream(
        requestBody: JSONObject,
        modelUrl:    String,
        endpoint:    LlmEndpoint
    ): Response {
        val url = buildChatCompletionsUrl(modelUrl)
        AppLogger.d(TAG, "远程请求 URL: $url")
        val headersBuilder = Headers.Builder()
            .add("Content-Type",  "application/json")
            .add("Cache-Control", "no-store")
            .add("Accept",        "text/event-stream")
        LlmProviderAdapter.bearerToken(endpoint)?.let {
            headersBuilder.add("Authorization", "Bearer $it")
        }
        // online 开关：追加网关契约头（聊天主路由不带 purpose 头），单机模式 no-op
        StarggleGateway.applyGatewayHeaders(headersBuilder, endpoint, purpose = null, forceJsonFormat = false)
        val headers = headersBuilder.build()
        val request = Request.Builder()
            .url(url)
            .post(requestBody.toString().toRequestBody(JSON_MEDIA_TYPE))
            .headers(headers)
            .build()
        return withContext(Dispatchers.IO) { client.newCall(request).execute() }
    }

    private suspend fun callLocalModelStream(requestBody: JSONObject, endpoint: LlmEndpoint): Response {
        val url = LlmProviderAdapter.ollamaChatUrl(endpoint)
        val request = Request.Builder()
            .url(url)
            .post(requestBody.toString().toRequestBody(JSON_MEDIA_TYPE))
            .build()
        return withContext(Dispatchers.IO) { client.newCall(request).execute() }
    }

    /** Gemini 原生 REST 独立调用（generateContent / streamGenerateContent） */
    private fun callGeminiNative(
        systemContent: String,
        userContent:   String,
        length:        Int,
        endpoint:      LlmEndpoint,
        inparamSys:    Map<String, Any?>,
        isStream:      Boolean,
        showThinking:  Boolean
    ): Flow<String> = flow {

        val geminiUrl = LlmProviderAdapter.geminiNativeUrl(endpoint, isStream)

        val body = buildGeminiRequest(systemContent, userContent, length, inparamSys, endpoint.isThink)
        // Gemini 的 Key 在查询串里，日志必须去掉 query，避免明文写入 logcat
        AppLogger.d(TAG, "Gemini 请求 URL: ${geminiUrl.substringBefore("?")}")

        val request = Request.Builder()
            .url(geminiUrl)
            .post(body.toString().toRequestBody(JSON_MEDIA_TYPE))
            .addHeader("Content-Type", "application/json")
            .build()

        val response = withContext(Dispatchers.IO) { client.newCall(request).execute() }
        response.use { resp ->
            if (!resp.isSuccessful) {
                val err = resp.body?.string() ?: ""
                throw IOException("Gemini请求失败: ${resp.code} — $err")
            }
            val source = resp.body?.source() ?: throw IOException("响应体为空")
            while (true) {
                val line = source.readUtf8Line() ?: break
                if (line.isBlank() || line.startsWith(": ")) continue
                val chunk = parseGeminiChunk(line, showThinking)
                if (chunk != null) emit(chunk)
            }
        }
    }.catch { e ->
        AppLogger.e(TAG, "Gemini调用失败", e)
        emit("错误: ${e.message}")
    }

    private fun buildChatCompletionsUrl(baseUrl: String): String {
        val url = baseUrl.trimEnd('/')
        return if (url.endsWith("/chat/completions")) url else "$url/chat/completions"
    }

    // =====================================================================
    // 请求体构建
    // =====================================================================

    private fun buildRequest(
        systemContent: String,
        userContent:   String,
        length:        Int,
        modelName:     String,
        isThink:       Boolean,
        isStream:      Boolean,
        provider:      Provider,
        inparamSys:    Map<String, Any?>,
        tools:         JSONArray? = null
    ): JSONObject {
        val chatModel = inparamSys["ChatModel"] as? String
        validateRequestLength(systemContent, userContent)
        val json = JSONObject()
        json.put("model",    modelName)
        json.put("messages", buildMessages(systemContent, userContent, modelName, inparamSys))
        json.put("stream",   isStream)
        val maxTokens = calculateMaxTokens(length, systemContent, inparamSys)
        json.put("max_tokens", maxTokens)

        when (provider) {
            // ── Claude ────────────────────────────────────────────────────
            Provider.CLAUDE -> {
                // Claude 不支持 temperature + thinking 同时出现（会报错）
                if (!isThink) json.put("temperature", 0.9)
                if (isThink) {
                    // budget_tokens 必须 < max_tokens 且 ≥1024（Anthropic 约束），否则直接 400；
                    // max_tokens 放不下思考预算时降级为普通请求
                    if (maxTokens > CLAUDE_THINKING_MIN) {
                        json.put("thinking", JSONObject().apply {
                            put("type", "enabled")
                            put("budget_tokens", minOf(CLAUDE_THINKING_BUDGET, (maxTokens - 512).coerceAtLeast(CLAUDE_THINKING_MIN)))
                        })
                    }
                }
                // Claude 不支持 repetition_penalty / presence_penalty，不写入
                if (chatModel == "1" || chatModel == "2") {
                    val responseFormat = JSONObject()
                    responseFormat.put("type", "json_object")
                    json.put("response_format", responseFormat)
                }
            }

            // ── DeepSeek ──────────────────────────────────────────────────
            Provider.DEEPSEEK -> {
                //DEEPSEEK官方2026.6.2最新文档支持的参数结构，没有明确更新就别动
                json.put("temperature", 0.9)
                val thinking = JSONObject()

                if(isThink&&chatModel!="0"){
                    thinking.put("type", "enabled")//思考模式
                }else{
                    thinking.put("type", "disabled")//非思考模式
                }
                json.put("thinking", thinking)
                if(chatModel=="1"||chatModel=="2"){
                    //chatModel=2 群聊模式需要固定返回json格式进行解析，当前只支持deepseek
                    val responseFormat = JSONObject()
                    responseFormat.put("type", "json_object")//json格式返回
                    json.put("response_format", responseFormat)
                }
                // 冒险模式/ReAct：附加 tools 参数用于 Function Calling
                if (tools != null && tools.length() > 0) {
                    json.put("tools", tools)
                }
            }

            // ── Grok ──────────────────────────────────────────────────────
            Provider.GROK -> {
                json.put("temperature", 0.9)
                // Grok 思考模式：grok-3-mini-beta / grok-3-beta 等，
                // 通过 reasoning_effort 参数控制
                if (isThink) {
                    json.put("reasoning_effort", "high")   // low / high / auto
                }
                if(chatModel=="1"||chatModel=="2"){
                    //chatModel=2 群聊模式需要固定返回json格式进行解析，当前只支持deepseek
                    val responseFormat = JSONObject()
                    responseFormat.put("type", "json_object")//json格式返回
                    json.put("response_format", responseFormat)
                }
            }

            // ── GPT / OpenAI ──────────────────────────────────────────────
            Provider.GPT -> {
                // o1/o3 系列不支持 temperature、system role 等，其他 GPT 正常
                val isOSeries = modelName.matches(Regex("o[13](-|mini|pro|\\b).*", RegexOption.IGNORE_CASE))
                if (!isOSeries) {
                    json.put("temperature",     0.9)
                    json.put("presence_penalty", 0.1)
                }
                if(chatModel=="1"||chatModel=="2"){
                    //chatModel=2 群聊模式需要固定返回json格式进行解析，当前只支持deepseek
                    val responseFormat = JSONObject()
                    responseFormat.put("type", "json_object")//json格式返回
                    json.put("response_format", responseFormat)
                }
            }

            // ── Qwen ──────────────────────────────────────────────────────
            Provider.QWEN -> {
                json.put("temperature", 0.9)
                json.put("repetition_penalty", 1.1)
                if (isThink) {
                    // 云端 Qwen-Plus / Qwen-Max 思考模式
                    json.put("enable_thinking", true)
                    // vLLM 部署的额外参数
                    json.put("chat_template_kwargs", JSONObject().put("enable_thinking", true))
                } else {
                    json.put("enable_thinking", false)
                    json.put("chat_template_kwargs", JSONObject().put("enable_thinking", false))
                }
                if (chatModel == "1" || chatModel == "2") {
                    val responseFormat = JSONObject()
                    responseFormat.put("type", "json_object")
                    json.put("response_format", responseFormat)
                }
            }

            // ── Ollama 本地 ───────────────────────────────────────────────
            Provider.LOCAL_OLLAMA -> {
                json.put("temperature", 0.9)
                if (chatModel == "1" || chatModel == "2") {
                    val responseFormat = JSONObject()
                    responseFormat.put("type", "json_object")
                    json.put("response_format", responseFormat)
                }
            }

            // ── OpenRouter（API 网关）────────────────────────────────────
            Provider.OPENROUTER -> {
                json.put("temperature", 0.9)
                // reasoning 开关下发（仅单机模式携带模型名；online 模式由
                // X-Starggle-Thinking 头在网关侧控制，body 不带）
                // 非思考模式显式禁用：混合推理模型（如 mimo）端点会默认自行思考，白耗 token；
                // 默认开思考的白名单模型不下发（部分端点 Reasoning mandatory 会 400）
                if (modelName.isNotBlank()) {
                    if (isThink) {
                        json.put("reasoning", JSONObject().apply {
                            put("enabled", true)
                        })
                    } else if (!LlmProviderAdapter.isDefaultThinkingModel(modelName)) {
                        json.put("reasoning", JSONObject().apply {
                            put("enabled", false)
                            put("exclude", true)
                        })
                    }
                }
                if(chatModel=="1"||chatModel=="2"){
                    //chatModel=2 群聊模式需要固定返回json格式进行解析，当前只支持deepseek
                    val responseFormat = JSONObject()
                    responseFormat.put("type", "json_object")//json格式返回
                    json.put("response_format", responseFormat)
                }
            }

            // ── MiMo（小米，OAI 兼容，含 reasoning_content）────────────────
            Provider.MIMO -> {
                json.put("temperature", 0.9)
                json.put("presence_penalty", 0.1)
                // reasoning 开关下发：混合推理模型默认自行思考，必须显式禁用才生效；
                // 默认开思考的白名单模型不下发禁用参数（端点可能强制 reasoning）
                if (modelName.isNotBlank()) {
                    if (isThink) {
                        json.put("reasoning", JSONObject().apply {
                            put("enabled", true)
                        })
                    } else if (!LlmProviderAdapter.isDefaultThinkingModel(modelName)) {
                        json.put("reasoning", JSONObject().apply {
                            put("enabled", false)
                            put("exclude", true)
                        })
                    }
                }
                if (chatModel == "1" || chatModel == "2") {
                    val responseFormat = JSONObject()
                    responseFormat.put("type", "json_object")
                    json.put("response_format", responseFormat)
                }
            }

            // ── Gemini OAI 兼容层 / 通用兜底 ─────────────────────────────
            Provider.GEMINI_OAI,
            Provider.OPENAI_COMPAT -> {
                json.put("temperature",     0.9)
                json.put("presence_penalty", 0.1)
                // reasoning 开关下发逻辑与 OpenRouter/MiMo 一致
                if (modelName.isNotBlank()) {
                    if (isThink) {
                        json.put("reasoning", JSONObject().apply {
                            put("enabled", true)
                        })
                    } else if (!LlmProviderAdapter.isDefaultThinkingModel(modelName)) {
                        json.put("reasoning", JSONObject().apply {
                            put("enabled", false)
                            put("exclude", true)
                        })
                    }
                }
                if (chatModel == "1" || chatModel == "2") {
                    val responseFormat = JSONObject()
                    responseFormat.put("type", "json_object")
                    json.put("response_format", responseFormat)
                }
            }

            Provider.GEMINI_NATIVE -> { /* 不走此分支 */ }
        }

        return json
    }

    /** Gemini 原生请求体（contents 格式） */
    private fun buildGeminiRequest(
        systemContent: String,
        userContent:   String,
        length:        Int,
        inparamSys:    Map<String, Any?>,
        isThink:       Boolean
    ): JSONObject {
        val json = JSONObject()

        // system_instruction
        if (!isEmpty(systemContent)) {
            json.put("system_instruction", JSONObject().put("parts",
                JSONArray().put(JSONObject().put("text", systemContent))
            ))
        }

        // contents（历史 + 当前）
        val contents = JSONArray()
        val hisChat  = inparamSys["HisChat"] as? List<Map<String, String>>
        if (!hisChat.isNullOrEmpty()) {
            for (chat in hisChat) {
                val u = chat["user_dialogue"]
                val a = chat["system_dialogue"]
                if (!u.isNullOrBlank()) contents.put(geminiTurn("user",  u))
                if (!a.isNullOrBlank()) contents.put(geminiTurn("model", a))
            }
        }
        contents.put(geminiTurn("user", userContent))
        json.put("contents", contents)

        // generationConfig
        val config = JSONObject()
        val maxTok = if (length > 0) length else DEFAULT_MAX_TOKENS
        config.put("maxOutputTokens", maxTok)
        config.put("temperature", 0.9)
        if (isThink && maxTok > GEMINI_THINKING_MIN) {
            config.put("thinkingConfig", JSONObject().apply {
                put("includeThoughts", true)
                // thinkingBudget 必须 < maxOutputTokens，否则 400；放不下时降级为普通请求
                put("thinkingBudget", minOf(CLAUDE_THINKING_BUDGET, (maxTok - 512).coerceAtLeast(GEMINI_THINKING_MIN)))
            })
        }
        json.put("generationConfig", config)
        return json
    }

    private fun geminiTurn(role: String, text: String): JSONObject =
        JSONObject().apply {
            put("role",  role)
            put("parts", JSONArray().put(JSONObject().put("text", text)))
        }

    // =====================================================================
    // 消息历史构建（OpenAI 格式通用）
    // =====================================================================

    private fun buildMessages(
        systemContent: String,
        userContent:   String,
        modelName:     String,
        inparamSys:    Map<String, Any?>
    ): JSONArray {
        val messages  = JSONArray()
        val userName  = inparamSys["userName"]  as? String ?: ""
        val roleName  = inparamSys["roleName"]  as? String ?: ""
        val chatModel = inparamSys["ChatModel"] as? String

        // o1/o3 系列不支持 system role，改为 developer role
        val isOSeries = modelName.matches(Regex("o[13](-|mini|pro|\\b).*", RegexOption.IGNORE_CASE))
        val systemRole = if (isOSeries) "developer" else "system"

        //系统提示词
        if (!isEmpty(systemContent)) {
            val processed = DataTool.setUserAndChar(systemContent, userName, roleName) ?: systemContent
            messages.put(JSONObject().apply {
                put("role",    systemRole)
                put("content", processed)
            })
        }

        //会话层顶部提示词
        val topPrompt = PromptBuilder.setTopMessage("",modelName,chatModel!!)
        if(!isEmpty(topPrompt)){
            messages.put(JSONObject().apply {
                put("role",    "user")
                put("content", topPrompt)
            })
        }

        val hisChat = inparamSys["HisChat"] as? List<Map<String, String>>
        if (!hisChat.isNullOrEmpty()) {
            addHistoryMessages(messages, inparamSys, systemContent, chatModel)
        }

        var processedUser = DataTool.setUserAndChar(userContent, userName, roleName) ?: userContent
        if (chatModel == "1" || chatModel == "2") {
            processedUser = normalizeParens(processedUser)
            val compulsory = (inparamSys["compulsorySettings"] as? String)?.let { normalizeParens(it) }
            if (!compulsory.isNullOrBlank()) processedUser += "\n\n$compulsory"
        }

        messages.put(JSONObject().apply {
            put("role",    "user")
            put("content", processedUser)
        })
        return messages
    }

    private fun addHistoryMessages(
        messages:  JSONArray,
        inparamSys: Map<String, Any?>,
        systemContent: String,
        chatModel: String?
    ) {
        val userName = inparamSys["userName"] as? String ?: ""
        val roleName = inparamSys["roleName"] as? String ?: ""
        val hisChat  = inparamSys["HisChat"] as? List<Map<String, String>> ?: return

        val checkLength = StringBuilder()
        for (chat in hisChat) {
            val u = chat["user_dialogue"]
            val a = chat["system_dialogue"]
            if (!u.isNullOrBlank()) {
                val p = run {
                    var t = DataTool.setUserAndChar(u, userName, roleName) ?: u
                    if (chatModel == "1" || chatModel == "2") t = normalizeParens(t)
                    t
                }
                messages.put(JSONObject().apply { put("role", "user");      put("content", p) })
                checkLength.append(p)
            }
            if (!a.isNullOrBlank()) {
                val p = run {
                    var t = DataTool.setUserAndChar(a, userName, roleName) ?: a
                    if (chatModel == "1" || chatModel == "2") t = normalizeParens(t)
                    t
                }
                messages.put(JSONObject().apply { put("role", "assistant"); put("content", p) })
                checkLength.append(p)
            }
        }
        optimizeHistoryLength(messages, checkLength.toString(), systemContent)
    }

    private fun optimizeHistoryLength(messages: JSONArray, checkLength: String, systemContent: String) {
        var total = checkLength.length + systemContent.length
        if (messages.length() > 1) total += messages.getJSONObject(1).optString("content", "").length
        AppLogger.d(TAG, "历史消息字数: $total")
        if (messages.length() > 7 && total > HISTORY_LENGTH_THRESHOLD) {
            val removeCount = minOf(4, messages.length() - 2)
            repeat(removeCount) { if (messages.length() > 2) messages.remove(2) }
        }
    }

    /** 中文括号 → 尖括号（场景动作标记） */
    private fun normalizeParens(s: String): String =
        s.replace("（", "<").replace("）", ">")
            .replace("(", "<").replace(")", ">")
            .replace("“", "「")
            .replace("”", "」")
            .replace(Regex("」[\\r\\n]*「"), "」\n「")

    // =====================================================================
    // 流式响应解析 —— OpenAI 兼容格式（Claude / GPT / DeepSeek / Grok / Qwen / Ollama）
    // =====================================================================

    /**
     * 解析单行 SSE 数据，返回文本增量；无有效内容返回 null
     *
     * 各厂商思考字段汇总：
     * - Claude   : delta.type == "thinking_delta" → delta.thinking
     *              delta.type == "text_delta"     → delta.text
     * - DeepSeek : delta.reasoning_content（思考）/ delta.content（正文）
     * - Grok     : delta.reasoning_content（思考）/ delta.content（正文）
     * - MiMo     : delta.reasoning_content（思考）/ delta.content（正文）
     * - GPT      : delta.content（无独立思考字段，o1 系列直接输出）
     * - Qwen     : delta.reasoning_content（思考）/ delta.content（正文）
     * - Ollama   : message.content（非 SSE，直接 JSON）
     */
    fun parseStreamChunk(line: String, provider: Provider = Provider.OPENAI_COMPAT, isThink: Boolean = false,showThinking: Boolean = true): String? {
        if (line.isBlank()) return null
        return try {
            val jsonStr = when {
                line.startsWith("data:") -> line.removePrefix("data:").trimStart()
                else -> line.trim()
            }
            if (jsonStr == "[DONE]") return null

            val data = JSONObject(jsonStr)
            if (isContentFiltered(data)) throw IOException("内容被第三方模型过滤")

            when (provider) {
                Provider.CLAUDE        -> extractClaudeContent(data, isThink, showThinking)
                Provider.DEEPSEEK,
                Provider.GROK,
                Provider.QWEN,
                Provider.MIMO          -> extractReasonerContent(data, isThink, showThinking)
                Provider.LOCAL_OLLAMA  -> extractOllamaContent(data)
                else                   -> extractOpenAIContent(data, isThink, showThinking)
            }
        } catch (e: IOException) {
            // 内容过滤错误需要向上传播，不能静默吞掉
            if (e.message == "内容被第三方模型过滤") throw e
            AppLogger.e(TAG, "解析失败: ${line.take(200)}", e)
            null
        } catch (e: Exception) {
            AppLogger.e(TAG, "解析失败: ${line.take(200)}", e)
            null
        }
    }

    // ── Claude ────────────────────────────────────────────────────────────
    /**
     * Claude SSE 事件类型：
     *   message_start       → 忽略
     *   content_block_start → 忽略（index 标记 thinking/text 块开始）
     *   content_block_delta → 核心增量
     *     delta.type = "thinking_delta" → delta.Thinking（思考内容）
     *     delta.type = "text_delta"     → delta.Text（正文内容）
     *   content_block_stop  → 忽略
     *   message_delta       → stop_reason 在此，忽略文本
     *   message_stop        → 忽略
     */
    private fun extractClaudeContent(data: JSONObject, isThink: Boolean, showThinking: Boolean): String? {
        val eventType = data.optString("type")
        if (eventType != "content_block_delta") return null

        val delta     = data.optJSONObject("delta") ?: return null
        val deltaType = delta.optString("type")

        return when (deltaType) {
            "thinking_delta" -> if (isThink && showThinking) delta.optString("thinking").ifBlank { null } else null
            // 流式增量只按空串判断：空白 token（如独立空格）是正文的一部分，不能丢
            "text_delta"     -> delta.optString("text").ifEmpty { null }
            else             -> null
        }
    }

    // ── DeepSeek / Grok / Qwen（reasoning_content 字段）─────────────────
    /**
     * reasoning_content：思考过程（流式逐字输出）
     * content          ：正文回答
     * 思考模式下两者都 emit；非思考模式只取 content
     */
    private fun extractReasonerContent(data: JSONObject, isThink: Boolean, showThinking: Boolean): String? {
        val choices = data.optJSONArray("choices") ?: return extractDirectContent(data)
        if (choices.length() == 0) return null
        val choice = choices.getJSONObject(0)

        // 流式 delta
        val delta = choice.optJSONObject("delta")
        if (delta != null) {
            val reasoning = delta.safeString("reasoning_content")
            val content   = delta.safeString("content")
            AppLogger.d(TAG, "解析 delta: reasoning='$reasoning', content='$content'")
            val shouldOutputReasoning = isThink && showThinking
            return when {
                shouldOutputReasoning && reasoning.isNotBlank() -> reasoning
                // 流式增量只按空串判断：空白 token（如独立空格）是正文的一部分，不能丢
                content.isNotEmpty()              -> content
                else                              -> null
            }
        }

        // 非流式 message
        val message = choice.optJSONObject("message")
        if (message != null) {
            val reasoning = message.safeString("reasoning_content")
            val content   = message.safeString("content")
            val shouldOutputReasoning = isThink && showThinking
            return when {
                shouldOutputReasoning && reasoning.isNotBlank() -> reasoning
                content.isNotBlank()              -> content
                else                              -> null
            }
        }
        return null
    }

    // ── GPT / OpenAI 兼容 ────────────────────────────────────────────────
    private fun extractOpenAIContent(data: JSONObject, isThink: Boolean = false, showThinking: Boolean = true): String? {
        val choices = data.optJSONArray("choices") ?: return extractDirectContent(data)
        if (choices.length() == 0) return null
        val choice = choices.getJSONObject(0)

        val delta = choice.optJSONObject("delta")
        if (delta != null) {
            val content = delta.optString("content", "")
            // 流式增量只按空串判断：空白 token（如独立空格）是正文的一部分，不能丢
            if (content.isNotEmpty()) return content
            // 兜底：部分兼容接口会把正文放在 reasoning（未开思考时）；
            // 开思考时 reasoning 是思考流，按 showThinking 门控，避免思考文本混进正文
            val reasoning = delta.optString("reasoning", "")
            if (reasoning.isNotBlank() && (!isThink || showThinking)) return reasoning
        }

        val message = choice.optJSONObject("message")
        if (message != null) {
            val content = message.optString("content", "")
            if (content.isNotBlank()) return content
        }
        return null
    }

    // ── Ollama 本地（/api/chat，非 SSE，每行一个 JSON）────────────────────
    /**
     * Ollama 响应格式（非 SSE）：
     * {"model":"...","message":{"role":"assistant","content":"你好"},"done":false}
     */
    private fun extractOllamaContent(data: JSONObject): String? {
        val message = data.optJSONObject("message") ?: return null
        // 流式增量只按空串判断：空白 token 是正文的一部分，不能丢
        return message.optString("content", "").ifEmpty { null }
    }

    // ── 直接字段兜底 ─────────────────────────────────────────────────────
    private fun extractDirectContent(data: JSONObject): String? {
        val content   = data.optString("content",   "")
        val response  = data.optString("response",  "")
        val reasoning = data.optString("reasoning", "")
        return content.ifBlank { response.ifBlank { reasoning.ifBlank { null } } }
    }

    // =====================================================================
    // 流式响应解析 —— Gemini 原生格式
    // =====================================================================

    /**
     * Gemini 原生 SSE 格式（streamGenerateContent?alt=sse）：
     * data: {"candidates":[{"content":{"parts":[{"text":"..."}],...}}],...}
     *
     * 思考内容在 parts 中 type=="thought" 的 part；
     * 正文内容在普通 text part。
     */
    private fun parseGeminiChunk(line: String, showThinking: Boolean = true): String? {
        return try {
            val jsonStr = if (line.startsWith("data:")) line.removePrefix("data:").trimStart() else line.trim()
            if (jsonStr == "[DONE]" || jsonStr.isBlank()) return null

            val data       = JSONObject(jsonStr)
            val candidates = data.optJSONArray("candidates") ?: return null
            if (candidates.length() == 0) return null

            val content    = candidates.getJSONObject(0).optJSONObject("content") ?: return null
            val parts      = content.optJSONArray("parts") ?: return null
            val sb         = StringBuilder()

            for (i in 0 until parts.length()) {
                val part  = parts.getJSONObject(i)
                val isThought = part.optBoolean("thought", false)  // Gemini 思考标记
                if (!showThinking && isThought) continue          // 开关关闭时跳过思考内容
                val text  = part.optString("text", "")
                // thought=true 为思考内容；目前统一输出（可按需过滤）
                // 流式增量只按空串判断：空白 token 是正文的一部分，不能丢
                if (text.isNotEmpty()) sb.append(text)
            }
            sb.toString().ifBlank { null }
        } catch (e: Exception) {
            AppLogger.e(TAG, "Gemini解析失败: ${line.take(200)}", e)
            null
        }
    }

    // =====================================================================
    // 内容过滤检测
    // =====================================================================

    /**
     * 检测各厂商的内容过滤标志：
     * - OpenAI/GPT  : choices[0].finish_reason == "content_filter"
     * - Claude      : choices[0].stop_reason   == "content_filter"（罕见）
     * - Gemini      : candidates[0].finishReason == "SAFETY" / "PROHIBITED_CONTENT"
     */
    private fun isContentFiltered(data: JSONObject): Boolean {
        val choices = data.optJSONArray("choices")
        if (choices != null && choices.length() > 0) {
            val choice = choices.getJSONObject(0)
            // OpenAI 格式
            if (choice.optString("finish_reason")        == "content_filter") return true
            if (choice.optString("native_finish_reason") == "PROHIBITED_CONTENT") return true
            // Claude stop_reason（message_delta 事件）
            val delta = choice.optJSONObject("delta")
            if (delta?.optString("stop_reason") == "content_filter") return true
        }
        // Gemini 原生
        val candidates = data.optJSONArray("candidates")
        if (candidates != null && candidates.length() > 0) {
            val reason = candidates.getJSONObject(0).optString("finishReason")
            if (reason == "SAFETY" || reason == "PROHIBITED_CONTENT") return true
        }
        return false
    }

    // =====================================================================
    // 工具方法
    // =====================================================================

    private fun calculateMaxTokens(length: Int, systemContent: String, inparamSys: Map<String, Any?>): Int {
        if (length > 0) return length
        val end = inparamSys["replyLengthEnd"] as? String
        if (!end.isNullOrBlank() && end.toIntOrNull() != null) return end.toInt()
        return if ("多人角色扮演" in systemContent) GROUP_CHAT_MAX_TOKENS else DEFAULT_MAX_TOKENS
    }

    private fun validateRequestLength(systemContent: String, userContent: String) {
        val total = systemContent.length + userContent.length
        if (total > MAX_REQUEST_LENGTH)
            throw IllegalArgumentException("请求报文过长，禁止访问。长度: $total")
    }

}

private fun JSONObject.safeString(key: String): String {
    return if (this.isNull(key)) "" else this.optString(key, "")
}