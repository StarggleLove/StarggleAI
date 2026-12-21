// data/service/MainContentStreamExtractor.kt
package com.ai.stargglechat.data.service

/**
 * main_content 字段增量提取器（有状态，单线程使用，一轮回复一个实例）
 *
 * 1v1 聊天 SSE 流式后，上游每次 emit 的是模型原始 JSON 文本增量
 * （如 {"char_core_check":"...、今晚 等任意碎片）。本类逐段喂入原始增量，
 * 定位 "main_content" 字段，把字段值解码后的安全前缀逐段吐出：
 * - 只发射「解码后 main_content 的单调增长前缀切片」，不重发、不跳字
 * - 前置字段（char_core_check/check_scene/role_basic_msg）与 <think> 段被吞掉，不发射
 * - 值的闭引号之后进入 DONE，summary_content 等后续字段不再发射
 * - 尾部不完整转义序列（\ 、\u4）扣留到下一段；flush 时丢弃（截断流残余噪声）
 *
 * 非 JSON 纯文本输出恒不发射，由调用方走 parseReplyChunk 整包兜底。
 */
class MainContentStreamExtractor {

    private enum class State { BEFORE_KEY, IN_VALUE, DONE }

    private var state = State.BEFORE_KEY

    /** BEFORE_KEY：累积原始文本，等 key 模式完整后一次性消费 */
    private val pending = StringBuilder()

    /** IN_VALUE：扣留的不完整转义序列（以 \ 开头，长度恒 ≤6） */
    private var held = ""

    private companion object {
        /** key 模式：字段名 + 可选空白 + 冒号 + 可选空白 + 值的开引号 */
        private val KEY_PATTERN = Regex("\"main_content\"\\s*:\\s*\"")

        /** key 前文本累积上限：模型未按格式输出时停止累积，防内存膨胀（调用方仍持整包兜底） */
        private const val PENDING_LIMIT = 64_000
    }

    /** 喂入一条原始增量，返回本次可安全发射的解码片段；无需发射返回空串 */
    fun feed(rawDelta: String): String {
        if (rawDelta.isEmpty() || state == State.DONE) return ""
        return when (state) {
            State.BEFORE_KEY -> feedBeforeKey(rawDelta)
            State.IN_VALUE -> {
                val s = held + rawDelta
                held = ""
                scanValue(s)
            }
            State.DONE -> ""
        }
    }

    /**
     * 流结束时调用。当前实现恒返回空串：扣留物必然是截断流尾部的不完整转义，
     * 解码无意义，选择丢弃而非把 \u4f 这类噪声打进气泡。
     */
    fun flush(): String = ""

    /** BEFORE_KEY：找 key 模式，命中后切 IN_VALUE 并消费剩余部分 */
    private fun feedBeforeKey(rawDelta: String): String {
        if (pending.length <= PENDING_LIMIT) pending.append(rawDelta)
        val match = KEY_PATTERN.find(pending) ?: return ""
        val rest = pending.substring(match.range.last + 1)   // 剩余部分从值的第一个字符开始（开引号已被正则消费）
        state = State.IN_VALUE
        pending.setLength(0)                                 // 释放前置字段占用的内存
        return scanValue(rest)
    }

    /**
     * IN_VALUE：扫描到未转义闭引号为止，逐字符解码转义序列；
     * 尾部不足的转义序列扣留到 held，等下一段拼接重扫
     */
    private fun scanValue(s: String): String {
        val out = StringBuilder()
        var i = 0
        while (i < s.length) {
            val c = s[i]
            when {
                c == '"' -> {                       // 未转义闭引号：值结束
                    state = State.DONE
                    return out.toString()
                }
                c == '\\' -> {
                    // 转义序列长度：\uXXXX 需 6 字符，其余需 2 字符
                    val need = if (i + 1 < s.length && s[i + 1] == 'u') 6 else 2
                    if (i + need > s.length) {      // 不完整转义：扣留，下一段重扫
                        held = s.substring(i)
                        return out.toString()
                    }
                    when (val e = s[i + 1]) {
                        'u' -> {
                            val code = s.substring(i + 2, i + 6).toIntOrNull(16)
                            if (code != null) out.append(code.toChar())
                            else out.append(s.substring(i, i + 6))   // 非法 hex：按字面输出，不抛异常
                        }
                        'n' -> out.append('\n')
                        't' -> out.append('\t')
                        'r' -> out.append('\r')
                        'b' -> out.append('\b')
                        'f' -> out.append(0x0C.toChar())
                        '"'  -> out.append('"')
                        '\\' -> out.append('\\')
                        '/'  -> out.append('/')
                        else -> out.append(e)       // 宽容：未知转义按字面输出（org.json 此处抛错）
                    }
                    i += need
                }
                else -> {
                    out.append(c)
                    i++
                }
            }
        }
        return out.toString()
    }
}
