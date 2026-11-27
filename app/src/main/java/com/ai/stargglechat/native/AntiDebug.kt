// native/AntiDebug.kt
package com.ai.stargglechat.native

import com.ai.stargglechat.config.AppLogger

/**
 * 反调试检测桥接（Phase 2: Native JNI 反调试）。
 *
 * ## 三层防护
 *
 * 1. **ptrace(PTRACE_TRACEME)** — .so 加载时自动执行（constructor 属性），
 *    抢先占用 ptrace 附加位，阻止调试器附加。
 *
 * 2. **TracerPid 轮询** — 后台线程每隔 5-15 秒（随机间隔）读取
 *    /proc/self/status 中的 TracerPid，非零则 SIGKILL 崩溃。
 *
 * 3. **Frida 检测** — 每 3 次轮询扫描 /proc/self/maps 中的
 *    frida/gadget/gum-js/linjector 等特征字符串。
 *
 * ## 启用条件
 *
 * 仅 Release 构建启用。调用方（StarggleChatApp）通过运行时
 * FLAG_DEBUGGABLE 判断，不在本类中引用 BuildConfig。
 *
 * ```
 * // StarggleChatApp.onCreate()
 * val isDebug = (applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0
 * if (!isDebug) {
 *     AntiDebug.start()
 * }
 * ```
 */
object AntiDebug {

    private const val TAG = "AntiDebug"

    /** .so 是否加载成功 */
    private val nativeAvailable: Boolean by lazy {
        try {
            System.loadLibrary("starggle_jni")
            true
        } catch (e: UnsatisfiedLinkError) {
            AppLogger.e(TAG, "Native library not available", e)
            false
        }
    }

    // ==================== Native 接口 ====================

    /** 启动后台反调试监控线程 */
    private external fun startMonitoring(): Boolean

    /** 停止后台监控 */
    private external fun stopMonitoring()

    /** 执行一次主动检测（同步返回） */
    private external fun detectDebugger(): Boolean

    // ==================== 公共 API ====================

    /**
     * 启动反调试防护。
     *
     * 应在 Application.onCreate() 中尽早调用（数据库初始化之前）。
     * 仅 Release 构建生效。
     *
     * @return true 如果监控成功启动，false 如果 Native 不可用或已在 Debug 模式
     */
    fun start(): Boolean {
        if (!nativeAvailable) {
            AppLogger.e(TAG, "Cannot start — native library unavailable")
            return false
        }
        val ok = startMonitoring()
        if (ok) {
            AppLogger.d(TAG, "Anti-debug monitoring started")
        } else {
            AppLogger.e(TAG, "Anti-debug monitoring already running or failed to start")
        }
        return ok
    }

    /**
     * 执行一次主动检测（同步），可在关键操作前调用。
     * 例如：解密 API Key 之前检查环境安全性。
     *
     * @return true 表示检测到调试器或 Frida
     */
    fun checkNow(): Boolean {
        if (!nativeAvailable) return false
        return detectDebugger()
    }
}
