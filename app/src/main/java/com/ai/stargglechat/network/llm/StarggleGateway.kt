// network/llm/StarggleGateway.kt
package com.ai.stargglechat.network.llm

import com.ai.stargglechat.config.ServerConfig
import com.ai.stargglechat.config.SwitchConfig
import com.ai.stargglechat.data.util.Propmt
import com.ai.stargglechat.network.service.CallModelStreamService
import okhttp3.Headers
import org.json.JSONArray
import org.json.JSONObject

/**
 * Starggle 云网关出站收口（online 模式专用）。
 *
 * 本文件是全仓**唯一**允许出现网关路由地址引用与 X-Starggle-* 自定义头的位置，
 * 由 [LlmCallPathStaticGuardTest] 的全仓白名单锁定；各服务文件只调用本对象的
 * helper，自身保持零网关字面量。
 *
 * 旧契约（3cc8eae 版 RoomAdventureCallService，2026-11 恢复）：
 * - POST ServerConfig.DEFAULT_LLM_URL（OpenAI 兼容 chat/completions）
 * - body.model = ""（网关按 X-Starggle-Purpose 选模型；主路由不带 purpose 头）
 * - messages 保留原始占位符，Propmt 展开由服务端 _replace_core_prompts 承担
 * - 头：Authorization 空值、X-Starggle-User-Id、X-Starggle-Thinking、
 *   X-Starggle-Response-Format（仅要求 json 输出时）
 *
 * 语音（TTS）不在网关范围：resolveVoice 仍走本地配置。
 *
 * 关（单机）模式下本对象所有方法均为 no-op 或原样透传，保证关态行为与历史
 * 版本字节级一致。
 */
object StarggleGateway {

    private const val HEADER_PURPOSE = "X-Starggle-Purpose"
    private const val HEADER_RESPONSE_FORMAT = "X-Starggle-Response-Format"
    private const val HEADER_THINKING = "X-Starggle-Thinking"
    private const val HEADER_USER_ID = "X-Starggle-User-Id"
    private const val AUTHORIZATION_NAME = "Authorization"
    private const val AUTHORIZATION_EMPTY = ""

    private const val THINKING_ON = "1"
    private const val THINKING_OFF = "0"
    private const val RESPONSE_FORMAT_JSON = "json_object"

    /** 网关按 purpose 选模型，客户端不上报模型名。 */
    private const val GATEWAY_MODEL_NAME = ""

    private const val COM_NAME = "Starggle"

    /** 网关出站地址（完整路径，completionsUrl 对 /chat/completions 结尾原样返回）。 */
    fun url(): String = ServerConfig.DEFAULT_LLM_URL

    /** online 模式统一 endpoint；不携带任何本地模型/运营商配置（模型由网关按 purpose 头选）。 */
    fun endpoint(userId: String, isThink: Boolean): LlmEndpoint = LlmEndpoint(
        userId = userId,
        modelId = "",
        comId = "",
        comName = COM_NAME,
        modelName = GATEWAY_MODEL_NAME,
        baseUrl = url(),
        apiKey = "",
        isThink = isThink,
        isStream = true,
        provider = CallModelStreamService.Provider.OPENAI_COMPAT,
        extraConfig = null
    )

    /** 主链路判定：main / null / blank 不带 purpose 头，由网关按主路由处理。 */
    fun isMainPurpose(purpose: String?): Boolean =
        purpose.isNullOrBlank() || purpose == ServerConfig.PURPOSE_MAIN

    /**
     * 追加网关契约头；关（单机）模式 no-op。
     * userId 与思考开关从 endpoint 取，与既有 bearerToken(endpoint) 风格一致。
     */
    fun applyGatewayHeaders(
        builder: Headers.Builder,
        endpoint: LlmEndpoint,
        purpose: String?,
        forceJsonFormat: Boolean
    ) {
        if (!SwitchConfig.isOnlineMode) return
        builder.add(AUTHORIZATION_NAME, AUTHORIZATION_EMPTY)
        if (endpoint.userId.isNotBlank()) {
            builder.add(HEADER_USER_ID, endpoint.userId)
        }
        purpose?.takeIf { !isMainPurpose(it) }?.let {
            builder.add(HEADER_PURPOSE, it)
        }
        if (forceJsonFormat) {
            builder.add(HEADER_RESPONSE_FORMAT, RESPONSE_FORMAT_JSON)
        }
        builder.add(HEADER_THINKING, if (endpoint.isThink) THINKING_ON else THINKING_OFF)
    }

    /** messages 出站口径：单机=客户端展开占位符；online=原始占位符上送（服务端展开）。 */
    fun outboundMessages(messages: JSONArray): JSONArray {
        if (SwitchConfig.isOnlineMode) return messages
        return Propmt.expandInMessages(messages)
    }

    /** 请求体出站口径：单机=原地展开；online=不动。 */
    fun expandOutboundRequestBody(requestBody: JSONObject) {
        if (SwitchConfig.isOnlineMode) return
        Propmt.expandInRequestBody(requestBody)
    }

    /** JSON 约束位置：单机=body.response_format；online=响应头（body 不带）。 */
    fun embedJsonFormatInBody(forceJsonFormat: Boolean): Boolean =
        forceJsonFormat && !SwitchConfig.isOnlineMode
}
