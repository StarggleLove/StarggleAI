// network/llm/LlmEndpoint.kt
package com.ai.stargglechat.network.llm

import com.ai.stargglechat.network.service.CallModelStreamService

/**
 * 一次 LLM 调用所需的全部本地配置。
 *
 * 由 [LlmConfigResolver] 从 Room（启用的模型 + 运营商）与 SecureStorage（真实 API Key）
 * 解析得到。调用链上只传这个不可变对象，不再各自硬编码 URL / 模型名 / Key。
 */
data class LlmEndpoint(
    val userId: String,
    val modelId: String,
    val comId: String,
    val comName: String,
    val modelName: String,
    val baseUrl: String,
    val apiKey: String,
    val isThink: Boolean,
    val isStream: Boolean,
    val provider: CallModelStreamService.Provider,
    val extraConfig: String? = null
)

/** 未配置可用的本地模型/运营商时抛出，调用方应把消息展示给用户。 */
class NoActiveModelException(message: String) : IllegalStateException(message)
