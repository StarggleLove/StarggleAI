// data/service/ChatReplyStreamAggregator.kt
package com.ai.stargglechat.data.service

/**
 * 1v1 聊天流式回复聚合器（单线程使用，一轮回复一个实例）
 *
 * 上游在流式模式下逐段 emit 模型原始 JSON 文本增量；用户显式关流式
 * （is_stream=0）或网关降级时整包 emit 一次。本类统一两种形态：
 * - 流式：经 [MainContentStreamExtractor] 逐段提取 main_content 解码前缀，交调用方 emit 给 UI
 * - 非流式/异形输出：流结束后 parseReplyChunk 整包兜底，正文一次性返回
 *
 * 流结束后 [finish] 一次性给出正文全文与 summary_content（记忆落库用）。
 */
class ChatReplyStreamAggregator {

    /** 模型原始输出累积（含前置字段与 summary_content），整包解析兜底用 */
    private val rawBuilder = StringBuilder()

    /** 已流式输出的正文累积，交给 handleReply 落库 */
    private val fullBuilder = StringBuilder()

    private val extractor = MainContentStreamExtractor()

    /** 是否已流式输出过正文（决定流结束走流式收尾还是整包兜底） */
    private var streamedAny = false

    private var summaryContent = ""

    /** 喂入一条上游 chunk；返回需 emit 给 UI 的正文增量，无需发射返回 null */
    fun feed(chunk: String): String? {
        rawBuilder.append(chunk)
        val delta = extractor.feed(chunk)
        if (delta.isEmpty()) return null
        streamedAny = true
        fullBuilder.append(delta)
        return delta
    }

    /** 流结束挂钩：当前实现恒返回 null（残余见 MainContentStreamExtractor.flush） */
    fun flushTail(): String? {
        val tail = extractor.flush()
        if (tail.isEmpty()) return null
        streamedAny = true
        fullBuilder.append(tail)
        return tail
    }

    /**
     * 流完全结束后调用一次：
     * - 走过流式：整包解析只为取 summary_content，正文已逐段 emit，禁止重复发射
     * - 未走流式：回落旧整包路径，fallbackText 非空时由调用方整段 emit 一次
     *
     * 已知分歧（均为病态输入，接受）：重复 key 时旧整包路径取后者、本路径取首个；
     * 非法转义时旧路径整段回退原文、本路径宽容解码继续。
     */
    fun finish(): FinishResult {
        val parsed = ChatStreamService.parseReplyChunk(rawBuilder.toString())
        if (!streamedAny) {
            // 整包兜底：正文与发射文本一致，一次性补发
            if (parsed.mainContent.isBlank()) return FinishResult("", "", null)
            summaryContent = parsed.summaryContent
            return FinishResult(parsed.mainContent, summaryContent, parsed.mainContent)
        }
        if (parsed.summaryContent.isNotBlank()) summaryContent = parsed.summaryContent
        return FinishResult(fullBuilder.toString(), summaryContent, null)
    }

    /** @param fallbackText 非 null 表示未走流式，需整段 emit 一次（与 fullContent 相同） */
    data class FinishResult(
        val fullContent: String,
        val summaryContent: String,
        val fallbackText: String?
    )
}
