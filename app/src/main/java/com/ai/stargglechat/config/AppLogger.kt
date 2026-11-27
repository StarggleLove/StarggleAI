package com.ai.stargglechat.config

import android.content.Context
import android.content.pm.ApplicationInfo
import android.util.Log

object AppLogger {
    // Android logcat 单条日志上限约 4KB，中文每字 3 字节，按 UTF-8 字节数限定更准确
    private const val MAX_LOG_BYTES = 3500

    /**
     * 是否 debug 构建（运行时 FLAG_DEBUGGABLE，口径与 StarggleChatApp 的反调试判定一致）。
     * 用于完整请求报文这类大体积、含用户内容的调试日志，Release 一律不输出。
     */
    @Volatile
    var isDebugBuild: Boolean = false
        private set

    fun init(context: Context) {
        isDebugBuild = (context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0
    }

    /** 敏感信息过滤正则：匹配 apiKey/Authorization/token 等参数值 */
    private val SENSITIVE_PATTERN = Regex(
        """(apiKey(?:Len|Prefix)?|api_key|Authorization|Bearer|token|secret|password)[=:]\s*[^\s,;)}"]+""",
        RegexOption.IGNORE_CASE
    )

    /** 对日志消息做敏感信息脱敏：将敏感值替换为 ***REDACTED*** */
    private fun sanitize(msg: String): String {
        return SENSITIVE_PATTERN.replace(msg) { mr ->
            val key = mr.groupValues[1]
            "$key=***REDACTED***"
        }
    }

    fun e(tag: String, msg: String, throwable: Throwable? = null) {
        if (throwable != null) {
            printLongLog(tag, sanitize(msg), Log::e)
            Log.e(tag, throwable.message, throwable)
        } else {
            printLongLog(tag, sanitize(msg), Log::e)
        }
    }

    fun w(tag: String, msg: String) = printLongLog(tag, sanitize(msg), Log::w)
    fun w(tag: String, msg: String, e: Exception) {
        printLongLog(tag, sanitize(msg + e.toString()), Log::w)
    }

    fun d(tag: String, msg: String) = printLongLog(tag, sanitize(msg), Log::d)

    /** 仅 debug 构建输出（完整请求报文/提示词等大体积日志用） */
    fun dDebug(tag: String, msg: String) {
        if (isDebugBuild) {
            printLongLog(tag, sanitize(msg), Log::d)
        }
    }

    private fun printLongLog(tag: String, msg: String, logFunc: (String, String) -> Int) {
        val bytes = msg.toByteArray(Charsets.UTF_8)
        if (bytes.size <= MAX_LOG_BYTES) {
            logFunc(tag, msg)
            return
        }

        val chunks = mutableListOf<String>()
        var byteStart = 0
        while (byteStart < bytes.size) {
            var byteEnd = minOf(byteStart + MAX_LOG_BYTES, bytes.size)
            // 避免在多字节字符中间切断（UTF-8 续字节以 10xxxxxx 开头）
            while (byteEnd < bytes.size && (bytes[byteEnd].toInt() and 0xC0) == 0x80) {
                byteEnd++
            }
            chunks.add(String(bytes, byteStart, byteEnd - byteStart, Charsets.UTF_8))
            byteStart = byteEnd
        }

        val total = chunks.size
        chunks.forEachIndexed { i, chunk ->
            logFunc(tag, "[${i + 1}/$total] $chunk")
            if (i < total - 1) {
                Thread.sleep(10)
            }
        }
    }
}