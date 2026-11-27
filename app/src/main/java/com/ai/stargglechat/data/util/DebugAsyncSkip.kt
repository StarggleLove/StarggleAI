package com.ai.stargglechat.data.util

/**
 * 调试旁路触发词识别：用户消息带「调试模式」或「debug」（忽略大小写）时，
 * 本轮跳过全部后台异步 LLM（Phase 6.5 四路叙事提取/世界状态对账/NPC 对账、
 * Phase 7 副本生成、老旧记忆总结），主 LLM 照常流式回复，
 * 便于单独观察主 LLM 行为、排查注入链路问题或节省 token。
 *
 * 判定口径：包含即命中（debug 大小写不敏感），不做整词边界限制——
 * 调试是人工主动行为，宽松匹配优先保证触发可靠。
 */
fun isDebugSkipAsyncMessage(text: String?): Boolean {
    if (text.isNullOrBlank()) return false
    return text.contains("调试模式") || text.contains("debug", ignoreCase = true)
}
