// network/llm/LlmProviderAdapter.kt
package com.ai.stargglechat.network.llm

import com.ai.stargglechat.network.service.CallModelStreamService.Provider
import org.json.JSONObject

/**
 * 本地直连各厂商时所需的 URL / 协议适配。
 *
 * 从 [com.ai.stargglechat.network.service.CallModelStreamService] 中抽出，
 * 供聊天、冒险、后台异步、TTS 共用；不持有任何状态。
 */
object LlmProviderAdapter {

    /** 厂商识别（与历史行为保持一致）。 */
    fun detect(modelName: String, url: String): Provider {
        val m = modelName.lowercase()
        val u = url.lowercase()
        return when {
            isLocalEnv(url) -> Provider.LOCAL_OLLAMA
            "openrouter" in u -> Provider.OPENROUTER
            "claude" in m -> Provider.CLAUDE
            "gpt" in m || "o1" in m || "o3" in m -> Provider.GPT
            "deepseek" in m -> Provider.DEEPSEEK
            "grok" in m -> Provider.GROK
            ("gemini" in m || "gemini" in u) &&
                    "openai" !in u &&
                    "chat/completions" !in u -> Provider.GEMINI_NATIVE
            "gemini" in m || "gemini" in u -> Provider.GEMINI_OAI
            "qwen" in m -> Provider.QWEN
            "mimo" in m -> Provider.MIMO
            else -> Provider.OPENAI_COMPAT
        }
    }

    fun isLocalEnv(url: String): Boolean =
        "localhost" in url.lowercase() || "127.0.0.1" in url

    /**
     * 默认开启思考的模型白名单（子串匹配，小写比对）。
     *
     * 这类混合推理模型的端点默认/强制携带思考：下发禁用参数可能被拒
     * （OpenRouter 部分端点 400 "Reasoning is mandatory for this endpoint
     * and cannot be disabled."），或与端点默认行为冲突。
     * 命中白名单时跳过 reasoning 禁用参数，思考与否交由端点默认行为决定
     * （客户端展示层仍按思考开关过滤 reasoning_content，不会漏进气泡）。
     */
    private val DEFAULT_THINKING_MODEL_PATTERNS = listOf(
        "glm-5",       // GLM-5 系混合推理（如 glm-5.3-flash）
        "minimax",     // MiniMax 混合推理（如 minimax-3.1-flash / MiniMax-M2）
        "deepseek-r1", // 纯推理模型，端点强制 reasoning
        "gemini",      // Gemini OAI 兼容层不接受 reasoning 对象，思考由 thinkingBudget 控制
    )

    /** 是否默认开启思考（思考关闭时不对其下发 reasoning 禁用参数）。 */
    fun isDefaultThinkingModel(modelName: String): Boolean {
        val m = modelName.lowercase()
        return DEFAULT_THINKING_MODEL_PATTERNS.any { it in m }
    }

    /**
     * OpenAI 协议（/chat/completions）地址。
     * - 已以 /chat/completions 结尾 → 原样返回
     * - Gemini 原生地址 → 改走其 OpenAI 兼容层
     * - Ollama 原生地址 → 走其 OpenAI 兼容层（不再使用 /api/chat）
     */
    fun completionsUrl(endpoint: LlmEndpoint): String {
        val raw = endpoint.baseUrl.trim().trimEnd('/')
        if (raw.isBlank()) {
            throw NoActiveModelException("模型「${endpoint.modelName}」的运营商未配置请求地址")
        }
        if (raw.endsWith("/chat/completions")) return raw

        return when (endpoint.provider) {
            Provider.GEMINI_NATIVE -> {
                val base = geminiBase(raw)
                "$base/openai/chat/completions"
            }
            Provider.LOCAL_OLLAMA -> if (raw.endsWith("/v1")) "$raw/chat/completions" else "$raw/v1/chat/completions"
            else -> "$raw/chat/completions"
        }
    }

    /**
     * Gemini 原生 REST 地址（generateContent / streamGenerateContent）。
     * API Key 放查询串，不放 Authorization。
     */
    fun geminiNativeUrl(endpoint: LlmEndpoint, isStream: Boolean): String {
        val action = if (isStream) {
            "streamGenerateContent?alt=sse&key=${endpoint.apiKey}"
        } else {
            "generateContent?key=${endpoint.apiKey}"
        }
        return "${geminiBase(endpoint.baseUrl)}/models/${endpoint.modelName}:$action"
    }

    /** Ollama 原生 /api/chat 地址（按配置的 host/port，不再写死 localhost:11434）。 */
    fun ollamaChatUrl(endpoint: LlmEndpoint): String {
        val raw = endpoint.baseUrl.trim().trimEnd('/')
        val base = raw.removeSuffix("/v1").removeSuffix("/api/chat")
        return "$base/api/chat"
    }

    /** 空 Key 不生成 Authorization 头（部分厂商收到空 Bearer 会直接 401）。 */
    fun bearerToken(endpoint: LlmEndpoint): String? =
        endpoint.apiKey.takeIf { it.isNotBlank() }

    /**
     * JSON 模式：只有 OpenAI 兼容协议支持 response_format。
     * 不支持的服务商靠上层宽松 JSON 解析兜底。
     */
    fun applyJsonFormat(body: JSONObject, provider: Provider) {
        when (provider) {
            Provider.OPENAI_COMPAT, Provider.GPT, Provider.GEMINI_OAI,
            Provider.MIMO, Provider.QWEN, Provider.GROK, Provider.DEEPSEEK,
            Provider.OPENROUTER -> {
                body.put("response_format", JSONObject().put("type", "json_object"))
            }
            else -> Unit
        }
    }

    private fun geminiBase(baseUrl: String): String {
        var u = baseUrl.trim().trimEnd('/')
        if (u.endsWith("/chat/completions")) u = u.removeSuffix("/chat/completions")
        if ("/openai" in u) u = u.substringBefore("/openai")
        if (u.contains("/models")) u = u.substringBefore("/models")
        u = u.trimEnd('/')
        return when {
            u.isBlank() -> "https://generativelanguage.googleapis.com/v1beta"
            u.endsWith("/v1beta") -> u
            u.endsWith("/v1") -> u.removeSuffix("/v1") + "/v1beta"
            else -> "$u/v1beta"
        }
    }
}
