// network/agent/AgentSpec.kt
package com.ai.stargglechat.network.agent

import org.json.JSONObject

/**
 * 一次性后台 Agent 的运行时描述（W1 统一执行层的配置单元）。
 *
 * 只承载「执行期」关注点：路由键、token/温度预算、解析器、空结果降级；
 * prompt 构建仍留在调用方（导演 A/B/C/D 各自的消息装配方法），
 * 这样迁移是行为等价的，不会改动任何提示词字节。
 *
 * @param name 日志标识（如 "director_a"）
 * @param purpose 模型路由键：ServerConfig.PURPOSE_MAIN 或 AsyncPurpose.asyncN
 * @param maxTokens 请求体 max_tokens
 * @param temperature 采样温度
 * @param rethrowContentFilter 内容安全拦截是否向上传播。
 *        A/B 为 true（首轮前置链依赖它终止本轮）；C/D 为 false（保持原语义：按空结果降级）。
 * @param empty 非致命失败（网络/解析/降级）时的兜底值
 * @param parse 从 OpenAI 响应 JSON 中解析结果
 */
data class AgentSpec<R>(
    val name: String,
    val purpose: String,
    val maxTokens: Int,
    val temperature: Double,
    val rethrowContentFilter: Boolean = true,
    val empty: () -> R,
    val parse: (JSONObject) -> R
)
