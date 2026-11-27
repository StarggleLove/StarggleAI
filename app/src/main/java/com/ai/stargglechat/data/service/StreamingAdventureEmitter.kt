// data/service/StreamingAdventureEmitter.kt
package com.ai.stargglechat.data.service

import com.ai.stargglechat.config.AppLogger
import com.ai.stargglechat.data.util.AgentPromptBuilder

/**
 * 流式冒险回复文本处理器
 *
 * 对 SSE 流式输出进行增量清洗，实时 emit 到 UI：
 * 1. 剥离 <think>...</think> 思考标签（状态机，跨 chunk 安全）
 * 2. 检测并剥离 [STATE:操作|目标] 状态标记（注意力锚，标记内容丢弃不执行）
 * 3. 应用流式安全清洗（去除 *、引号统一、角色名前缀剥离等）
 * 4. 通过 emit 回调实时输出清洗后的文本块
 * 5. flush() 返回最终完整文本供存储
 *
 * [STATE] 注意力锚机制：主 LLM 输出 [STATE] 标记以在生成过程中锚定对世界设定的注意力。
 * 标记在流式输出时由此 emitter 剥离并丢弃，不执行任何状态变更。
 * 实际状态变更与一致性审计由 Phase 6.5d reconcileWorldState 审计 LLM 异步处理。
 */
class StreamingAdventureEmitter(
    private val roleName: String
) {
    companion object {
        private const val TAG = "StreamingAdventureEmitter"
        private val STATE_MARKER_REGEX = Regex(AgentPromptBuilder.STATE_MARKER_PATTERN)
        // 匹配宽松的 [STATE...]/【STATE...】 残留标记：
        // 覆盖 STATE_MARKER_REGEX 未命中的格式——裸 [STATE]、逗号格式 [STATE:group_check,自洽原因:...]、
        // 空格格式 [STATE:ok 说明] 等。以首个 [\]】] 闭合（嵌套 JSON 数组的完整管道标记由主正则处理）。
        private val LOOSE_STATE_REGEX = Regex("""[\[【]\s*STATE[^\]】]*[\]】]""")
        // 匹配未闭合的部分 STATE 标记前缀（流中断/模型截断导致），自该处起整段丢弃，
        // 防止 flush 将残留的 [STATE / [STATE:ok 作为纯文本输出成裸 "STATE"
        private val PARTIAL_STATE_PREFIX_REGEX = Regex("""[\[【]\s*STATE(?::[^\]】]*)?$""")
        // 匹配 XML/HTML 标签：用于剥离模型可能在正文中输出的原始 function call 标签
        // 如 <function_calls>、<invoke name="...">、<parameter ...>、</invoke> 等
        // [=\s] 同时兼容标准属性语法（<tag attr="v">）和非标准 = 语法（<function=name>、<parameter=name>）
        private val XML_TAG_REGEX = Regex("</?[a-zA-Z_][\\w]*(?:[=\\s][^>]*)?/?>")

        // 匹配模型以纯文本形式输出的 function call JSON 参数（</?tag> 剥离后残留的 JSON 数组/对象）
        // 如 [{"query":"马疤","type":"role"},...] 或 {"queries":[...]}
        // 使用非贪婪 [\s\S]*? 匹配，配合 function-call 特征字段名（query/type/queries/keyword）避免误伤叙事文本
        private val FUNC_CALL_JSON_REGEX = Regex(
            """\[\s*\{[\s\S]*?"(?:query|type|keyword|homeMapName|powerKeyword|entity_name)"[\s\S]*?\}\s*\]|""" +
            """\{\s*"(?:queries|keyword|entity_name)"[\s\S]*?\}"""
        )

        // 缓冲区硬上限，防止模型陷入输出循环导致 OOM
        // buffer 仅在 SSE chunk 间暂存未确认安全的文本片段，正常不会超过 4KB
        private const val MAX_BUFFER_BYTES = 64 * 1024       // 64KB
        // result 累积完整回复文本，256KB 覆盖极其冗长的冒险叙事（约 8万汉字）
        private const val MAX_RESULT_CHARS = 256 * 1024      // 256K chars ≈ 0.5MB
    }

    // 累积的全部清洗后文本（flush 时返回，用于存储）
    private val result = StringBuilder()
    // 暂存缓冲区：尚未确认安全的文本（可能包含不完整的标签/标记）
    private val buffer = StringBuilder()
    // 初始累积缓冲区：用于跨 chunk 的角色名前缀检测（如 "旁" + "白：" 需合并后判断）
    private val initialBuffer = StringBuilder()
    // 是否在 <think> 标签内部（跨 chunk 持续状态）
    private var inThink = false
    // 是否已处理首次输出（用于角色名前缀剥离）
    private var firstEmit = true
    // 上一段文本是否以空格结尾（用于跨段空格合并，避免 "a  " + " b" → "a  b"）
    private var prevEndsWithSpace = false
    // result 是否已超过上限（超限后停止写入，记录一次警告）
    private var resultOverflow = false

    // ==================== 公开方法 ====================

    /**
     * 获取当前已累积的清洗后部分文本（用于流中断时的 LLM 续写/对话前缀续写）。
     *
     * 注意：此方法返回的是已清洗文本（不含角色名前缀、[STATE] 标记等），
     * 与 [flush] 不同，此方法不消费缓冲区中的未处理内容。
     *
     * @return 已累积的清洗后文本（可能为空字符串）
     */
    fun getPartialContent(): String = result.toString()

    /**
     * 喂入一个原始文本块（来自 SSE 流的 parseStreamChunk 结果）
     *
     * @param rawChunk 原始文本块（单个 delta.content，非空）
     * @param emit     清洗后文本块的发射回调（suspend，直接 emit 到 UI Flow）
     */
    suspend fun feed(rawChunk: String, emit: suspend (String) -> Unit) {
        if (rawChunk.isEmpty()) return
        // 缓冲区硬上限保护：超出后强制清空安全前缀，丢弃最旧的不完整标签
        if (buffer.length + rawChunk.length > MAX_BUFFER_BYTES) {
            AppLogger.w(TAG, "缓冲区超限 (${buffer.length} + ${rawChunk.length} > $MAX_BUFFER_BYTES)，强制截断")
            // 丢弃缓冲区中可能的不完整标签前缀，只保留最新 chunk
            buffer.clear()
            inThink = false
        }
        buffer.append(rawChunk)
        processBuffer(emit)
    }

    /**
     * 流结束，输出剩余缓冲内容，返回最终完整文本
     *
     * 处理未闭合标签（未闭合的 <think> 直接丢弃；未闭合的 XML 标签当作普通文本输出）。
     *
     * @param emit 清洗后文本块的发射回调
     * @return 最终完整文本（所有已 emit 文本的拼接，用于 cleanAdventureReply → 存储）
     */
    suspend fun flush(emit: suspend (String) -> Unit): String {
        if (inThink) {
            // 未闭合的 <think> 块直接丢弃（模型输出截断导致）
            AppLogger.d(TAG, "flush: 丢弃未闭合的 <think> 块 (${buffer.length} chars)")
            buffer.clear()
            inThink = false
        }
        // 处理缓冲区中可能遗留的安全文本
        processBuffer(emit)

        // 缓冲区剩余内容：不再等待部分标签补全。先剥离残留的 [STATE] 标记——
        // 完整但宽松格式（裸 [STATE]、逗号格式）+ 流中断导致的未闭合前缀（[STATE / [STATE:ok），
        // 否则 cleanSegment 剥离 [ ] 后会残留裸 "STATE" 泄漏到正文末尾
        if (buffer.isNotEmpty()) {
            var leftover = buffer.toString()
            leftover = LOOSE_STATE_REGEX.replace(leftover, "")
            leftover = PARTIAL_STATE_PREFIX_REGEX.replace(leftover, "")
            if (leftover.isNotEmpty()) {
                AppLogger.d(TAG, "flush: 输出剩余缓冲区内容 (${leftover.length} chars)")
                commitText(leftover, emit)
            }
            buffer.clear()
        }

        // 兜底：initialBuffer 中仍有未发射的文本（如总输出极短，不足 maxPrefixLen 且无前缀匹配）
        if (firstEmit && initialBuffer.isNotEmpty()) {
            var text = initialBuffer.toString().trimStart()
            val trimmedRoleName = roleName.replace(" ", "")
            for (prefix in listOf("$roleName：", "$roleName:", "${trimmedRoleName}：", "${trimmedRoleName}:")) {
                if (text.startsWith(prefix)) {
                    text = text.removePrefix(prefix).trimStart()
                    break
                }
            }
            if (text.isNotEmpty()) {
                emit(text)
                if (result.length < MAX_RESULT_CHARS) {
                    result.append(text)
                } else if (!resultOverflow) {
                    resultOverflow = true
                    AppLogger.w(TAG, "结果文本超限 (${result.length} > $MAX_RESULT_CHARS)，停止累积，回复将截断存储")
                }
            }
        }

        if (resultOverflow) {
            AppLogger.w(TAG, "flush: 回复文本被截断 (resultLen=${result.length}, overflow=true)，后续对话可能丢失上下文")
        }
        return result.toString()
    }

    // ==================== 核心状态机 ====================

    /**
     * 处理暂存缓冲区，从安全前缀中剥离标签/标记，提交安全文本
     *
     * 每次 feed 或 flush 后调用。循环处理直到缓冲区清空或遇到需等待更多数据的部分标签。
     */
    private suspend fun processBuffer(emit: suspend (String) -> Unit) {
        while (buffer.isNotEmpty()) {
            val text = buffer.toString()

            // ---- 状态：在 <think> 内部 ----
            if (inThink) {
                val endIdx = text.indexOf("</think>")
                if (endIdx >= 0) {
                    // 找到结束标签，丢弃整个 <think>...</think> 区间
                    buffer.delete(0, endIdx + 8) // len("</think>") = 8
                    inThink = false
                    continue // 继续处理 think 块之后的文本
                }
                // 未找到 </think>：检查末尾是否存在 </think> 的部分前缀
                // 保留部分前缀以防止跨 chunk 截断（如本次收到 "</thi"，下次补 "nk>"）
                val partialLen = partialEndLength(text, "</think>")
                if (partialLen > 0) {
                    val keep = text.substring(text.length - partialLen)
                    buffer.clear()
                    buffer.append(keep)
                } else {
                    // 无部分前缀，整个缓冲都在 think 内 → 全部丢弃
                    buffer.clear()
                }
                break // 等待更多数据
            }

            // ---- 状态：不在 <think> 内 ----

            // 情况 A：寻找 <think> 开始标签
            val thinkIdx = text.indexOf("<think>")
            if (thinkIdx >= 0) {
                // 输出 <think> 之前的文本，进入 think 模式
                commitText(text.substring(0, thinkIdx), emit)
                buffer.delete(0, thinkIdx + 7) // len("<think>") = 7
                inThink = true
                continue
            }

            // 快速路径：绝大多数正文 chunk 不含任何方括号，直接跳过 STATE 标记相关扫描
            // （STATE 标记只在正文末尾出现，99% 的 chunk 扫描是纯浪费）
            val hasSquareBracket = text.contains('[') || text.contains('【')

            // 情况 B：寻找完整的 [STATE:...] 标记
            val markerMatches =
                if (hasSquareBracket) STATE_MARKER_REGEX.findAll(text).toList() else emptyList()

            // 情况 C：寻找未闭合的 STATE 标记（[STATE / 【STATE 开头但无对应的 ] 或 】 结尾）。
            // 搜索 [STATE 而非 [STATE:：裸 [STATE、[STATE:xxx、逗号格式等统一走此检测，
            // 只要有闭合括号（含裸 [STATE]）即视为完整标记，交由宽松正则剥离。
            var unclosedStateStart = -1
            var stateIdx = -1
            var stateIdxCn = -1
            if (hasSquareBracket) {
                val stateIdxEn = text.indexOf("[STATE")
                stateIdxCn = text.indexOf("【STATE")
                stateIdx = when {
                    stateIdxEn >= 0 -> stateIdxEn
                    stateIdxCn >= 0 -> stateIdxCn
                    else -> -1
                }
            }
            if (stateIdx >= 0) {
                val isCn = stateIdx == stateIdxCn
                // [STATE / 【STATE 均为 6 字符，内容从 stateIdx+6 起（含可选的 :）
                if (isCn) {
                    // 中文括号【】：内层 JSON 的 [] 是不同字符，直接找 】
                    val closeBracket = text.indexOf('】', stateIdx + 6)
                    if (closeBracket < 0) unclosedStateStart = stateIdx
                } else {
                    // 英文括号 []：内层 JSON 可能含嵌套 []（如 {"tags":["a","b"]}）
                    // 用深度计数查找匹配的闭合括号，避免把 JSON 数组的 ] 误判为闭合
                    var depth = 0
                    var matchingClose = -1
                    for (i in (stateIdx + 6) until text.length) {
                        when (text[i]) {
                            '[' -> depth++
                            ']' -> if (depth == 0) { matchingClose = i; break } else depth--
                        }
                    }
                    if (matchingClose < 0) unclosedStateStart = stateIdx
                }
            }

            // 情况 D：检查末尾是否存在 <think> 或 STATE 标记的部分前缀（可能跨 chunk）
            val partialThinkStart = partialEndLength(text, "<think>")
            val partialStateStartEn =
                if (hasSquareBracket) partialEndLength(text, "[STATE:") else 0
            val partialStateStartCn =
                if (hasSquareBracket) partialEndLength(text, "【STATE:") else 0
            val partialStateStart = maxOf(partialStateStartEn, partialStateStartCn)

            // 检查未闭合的 XML 标签（防止跨 chunk 拆分标签时部分标签文本泄漏到 UI）
            val unclosedXmlStart = findUnclosedXmlTagStart(text)

            // 无标记、无部分前缀、无未闭合标签 → 全部安全，直接提交
            if (markerMatches.isEmpty() && unclosedStateStart < 0 &&
                partialThinkStart == 0 && partialStateStart == 0 &&
                unclosedXmlStart < 0
            ) {
                commitText(text, emit)
                buffer.clear()
                break
            }

            // 计算安全文本前缀的截止位置（取所有"不安全"起点的最小值）
            var safeEnd = text.length
            val firstMarker = markerMatches.firstOrNull()
            if (firstMarker != null) {
                safeEnd = minOf(safeEnd, firstMarker.range.first)
            }
            if (unclosedStateStart >= 0) {
                safeEnd = minOf(safeEnd, unclosedStateStart)
            }
            if (partialThinkStart > 0) {
                safeEnd = minOf(safeEnd, text.length - partialThinkStart)
            }
            if (partialStateStart > 0) {
                safeEnd = minOf(safeEnd, text.length - partialStateStart)
            }
            if (unclosedXmlStart >= 0) {
                safeEnd = minOf(safeEnd, unclosedXmlStart)
            }

            // 提交安全前缀
            if (safeEnd > 0) {
                commitText(text.substring(0, safeEnd), emit)
            }

            // 如果安全前缀恰好结束于一个完整的 STATE 标记 → 记录日志，丢弃标记（不执行状态变更）
            if (firstMarker != null && safeEnd == firstMarker.range.first) {
                val action = firstMarker.groupValues[1]
                val target = firstMarker.groupValues[2]
                if (action in AgentPromptBuilder.STATE_ACTIONS) {
                    // 常规 ok 锚每轮一个，不记日志避免噪音；其余标记记录动作便于排查
                    if (action != "ok") {
                        AppLogger.d(TAG, "[STATE] 流式剥离: $action target=$target （注意力锚，内容丢弃）")
                    }
                } else {
                    AppLogger.d(TAG, "[STATE] 未知操作类型: $action，跳过")
                }
                // 删除已处理的标记，继续循环处理后续文本
                buffer.delete(0, safeEnd + firstMarker.value.length)
                continue
            }

            // 保留从 safeEnd 开始的剩余部分，等待下一次 feed
            buffer.delete(0, safeEnd)
            break
        }
    }

    // ==================== 文本提交与清洗 ====================

    /**
     * 将一段确定安全的文本清洗后发射到 UI，同时追加到 result
     *
     * 首次发射时累积 initialBuffer 以处理跨 chunk 的角色名前缀：
     * - 若当前累积文本以 "角色名：" 开头 → 剥离后发射
     * - 若累积文本可能是前缀的部分匹配（如 "Mark" 是 "Mark：" 的前缀）→ 暂不发射，等待更多数据
     * - 若累积文本足够长（>= 最长前缀长度）且无匹配 → 确认无前缀，发射全部累积文本
     */
    private suspend fun commitText(text: String, emit: suspend (String) -> Unit) {
        var cleaned = cleanSegment(text)
        if (cleaned.isEmpty()) return

        // 跨段空格合并：前一段以空格结尾 → 剔除当前段的开头空格
        if (prevEndsWithSpace && cleaned.startsWith(' ')) {
            cleaned = cleaned.trimStart()
        }
        if (cleaned.isEmpty()) return

        // 首次输出：累积 initialBuffer 以处理跨 chunk 前缀
        if (firstEmit) {
            initialBuffer.append(cleaned)

            val combined = initialBuffer.toString().trimStart()
            if (combined.isEmpty()) return

            val trimmedRoleName = roleName.replace(" ", "")
            val prefixes = listOf(
                "$roleName：", "$roleName:",
                "${trimmedRoleName}：", "${trimmedRoleName}:"
            )
            val maxPrefixLen = prefixes.maxOf { it.length }

            // 尝试剥离前缀
            var prefixStripped = false
            for (prefix in prefixes) {
                if (combined.startsWith(prefix)) {
                    cleaned = combined.removePrefix(prefix).trimStart()
                    prefixStripped = true
                    break
                }
            }

            if (prefixStripped) {
                // 前缀已剥离，后续不再检查
                firstEmit = false
                if (cleaned.isEmpty()) return
            } else if (combined.length >= maxPrefixLen) {
                // 累积长度已超过最长前缀，确认无前缀
                firstEmit = false
                cleaned = combined
            } else {
                // 累积长度尚不足判断 —— 可能为跨 chunk 部分前缀，暂不发射
                return
            }
        }

        if (cleaned.isEmpty()) return

        // 记录结尾空格状态（供下一段合并用）
        prevEndsWithSpace = cleaned.endsWith(' ')

        // 发射到 UI 并累积（result 有硬上限保护）
        emit(cleaned)
        if (result.length < MAX_RESULT_CHARS) {
            result.append(cleaned)
        } else if (!resultOverflow) {
            resultOverflow = true
            AppLogger.w(TAG, "结果文本超限 (${result.length} > $MAX_RESULT_CHARS)，停止累积，回复将截断存储")
        }
    }

    /**
     * 流式安全清洗（dealOutMsg 子集，适用于增量文本段）
     *
     * 以下操作来自 dealOutMsg，均为单段内安全（无需跨段上下文）：
     * - 去除 *（动作标记）
     * - 剩余 < > → ( )（已在 think 处理之后，剩余为普通尖括号）
     * - 去除直双引号 "
     * - 统一弯引号 → 方引号 「」
     * - 数字后 ) ）→ ，
     * - 去重连续同一标点
     * - 合并连续空白符 → 单个空格
     */
    private fun cleanSegment(text: String): String {
        var s = text
            .replace("*", "")
            // 剥离模型可能输出的原始 XML 标签（function_calls / invoke / parameter 等）
            // 必须在 < > 转 ( ) 之前执行，否则标签被破坏后无法匹配
            .replace(XML_TAG_REGEX, "")
            // 剥离 XML 标签剥离后残留的 JSON function call 参数块
            // （模型以纯文本输出 tool_call 参数时，body 中的 JSON 数组/对象不会被 XML_TAG_REGEX 匹配）
            .replace(FUNC_CALL_JSON_REGEX, " ")
            .replace("<", "(")
            .replace(">", ")")
            .replace("\"", "")
            .replace("“", "「")  // "
            .replace("”", "」")  // "
            // 过滤 JSON null 字面值（opt() 返回 null 时，optString 会返回字面字符串 "null"）
            .replace(Regex("\\bnull\\b"), "")
        // 数字后 ) ）→ ，
        s = Regex("(\\d+)[)）]").replace(s, "$1，")
        // 剥离完整但宽松格式的 [STATE]/[STATE:...] 残留标记
        // （STATE_MARKER_REGEX 未命中的裸 [STATE]、逗号格式 [STATE:group_check,自洽:...]、
        // 空格格式 [STATE:ok 说明]，含跨 chunk 拼合后落入同一段的场景）
        // 快速路径：段内无方括号时跳过正则，省去绝大多数正文 chunk 的扫描
        if (s.contains('[') || s.contains('【')) {
            s = LOOSE_STATE_REGEX.replace(s, "")
        }
        // 剥离残留的 JSON/STATE 括号字符（安全网）
        // STATE 标记中若 JSON 值含嵌套数组（如 {"tags":["a"]}），
        // 正则可能只匹配到内层 ] 导致外层 }] 泄漏，此处兜底清除
        s = s.replace("{", "")
            .replace("}", "")
            .replace("[", "")
            .replace("]", "")
        // 去重连续同一标点（，。！？、）
        s = Regex("([，。！？、])\\1+").replace(s, "$1")
        // 合并连续空白符 → 单个空格
        s = Regex("\\s+").replace(s, " ")
        return s
    }

    // ==================== 工具方法 ====================

    /**
     * 检查 [text] 的末尾是否以 [target] 的部分前缀结尾。
     *
     * 用于检测跨 chunk 截断的标签（如 "</thin" 可能是 "</think>" 的前半部分）。
     *
     * @return 匹配到的部分前缀长度（1..target.length-1），无匹配时返回 0
     */
    private fun partialEndLength(text: String, target: String): Int {
        for (len in (target.length - 1) downTo 1) {
            if (text.endsWith(target.substring(0, len))) {
                return len
            }
        }
        return 0
    }

    /**
     * 查找 [text] 中最后一个未闭合的 XML 标签起始位置。
     *
     * 未闭合的 XML 标签定义：`<` 后跟字母/`/`/`!`（标签名起始字符），
     * 且之后没有 `>` 闭合。用于防止跨 chunk 拆分标签时部分标签文本泄漏到 UI。
     *
     * @return `<` 的字符索引，无未闭合标签时返回 -1
     */
    private fun findUnclosedXmlTagStart(text: String): Int {
        val lastLt = text.indexOfLast { it == '<' }
        if (lastLt < 0) return -1
        val afterLt = text.substring(lastLt)
        // 已经有 '>' 闭合 → 不是未闭合标签
        if (afterLt.indexOf('>') >= 0) return -1
        // 检查 < 后是否跟标签名起始字符（字母、/、!）
        if (afterLt.length >= 2) {
            val next = afterLt[1]
            if (next.isLetter() || next == '/' || next == '!') {
                return lastLt
            }
        }
        // afterLt 只有一个字符 `<`（是最后一个字符）→ 可能是不完整标签的开始
        if (afterLt.length == 1) return lastLt
        return -1
    }
}
