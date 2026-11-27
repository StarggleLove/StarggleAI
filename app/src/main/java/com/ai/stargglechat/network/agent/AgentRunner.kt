// network/agent/AgentRunner.kt
package com.ai.stargglechat.network.agent

import com.ai.stargglechat.config.AppLogger
import com.ai.stargglechat.network.service.ContentFilteredException
import kotlinx.coroutines.CancellationException
import org.json.JSONArray
import org.json.JSONObject

/**
 * 一次性后台 Agent 的统一生命周期：
 *
 * 1. 组装非流式请求体（messages / stream=false / max_tokens）；
 * 2. 执行（由调用方注入，实际是 executeNonStreaming + purpose 路由）；
 * 3. 解析；
 * 4. 失败降级。
 *
 * 异常契约（与迁移前的四处 try/catch 逐条对齐）：
 * - [CancellationException] 原样抛出（用户终止/页面退出）；
 * - [ContentFilteredException]：spec.rethrowContentFilter=true 时原样抛出，
 *   否则按空结果降级（C/D 原语义）；
 * - 其余异常：打日志 + 返回 spec.empty()，不阻断主流程。
 */
object AgentRunner {

    private const val TAG = "AgentRunner"

    suspend fun <R> run(
        spec: AgentSpec<R>,
        messages: JSONArray,
        execute: suspend (JSONObject) -> JSONObject
    ): R {
        val requestBody = JSONObject().apply {
            put("messages", messages)
            put("stream", false)
            put("max_tokens", spec.maxTokens)
        }
        return try {
            spec.parse(execute(requestBody))
        } catch (e: CancellationException) {
            throw e
        } catch (e: ContentFilteredException) {
            if (spec.rethrowContentFilter) throw e
            AppLogger.w(TAG, "${spec.name} 内容安全拦截，按空结果降级: ${e.message}")
            spec.empty()
        } catch (e: Exception) {
            AppLogger.w(TAG, "${spec.name} 调用失败: ${e.message}")
            spec.empty()
        }
    }
}
