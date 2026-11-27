// native/EnvironmentCheck.kt
package com.ai.stargglechat.native

import com.ai.stargglechat.config.AppLogger

/**
 * 运行时环境检测桥接（Phase 3: 模拟器 + Root + 框架检测）。
 *
 * ## 检测维度
 *
 * | 维度 | 特征数 | 阈值 | 说明 |
 * |------|--------|------|------|
 * | 模拟器 | 15+ | ≥4 分 | QEMU 属性、硬件指纹、管道文件 |
 * | Root | 20+ | ≥3 分 | su 路径、Magisk、SuperSU、SELinux |
 * | Xposed | 4 | 任一命中 | XposedBridge.jar、包目录 |
 * | 开发者模式 | 2 | 任一命中 | adbd 运行、debuggable |
 *
 * ## 风险等级
 *
 * | 等级 | 含义 | 建议策略 |
 * |------|------|---------|
 * | 0 CLEAN | 环境干净 | 全功能 |
 * | 1 LOW | 可疑属性 | 记录日志 |
 * | 2 MEDIUM | 模拟器/开发者模式 | 禁用离线缓存 |
 * | 3 HIGH | Root 设备 | 强制在线验证 |
 * | 4 CRITICAL | Root+模拟器/Xposed | 限制核心功能 |
 *
 * ## 设计原则
 *
 * **不阻止运行**。环境检测结果仅用于功能降级，
 * 不会导致崩溃或闪退。这样：
 * - 避免误杀正常用户（某些定制 ROM 误报 test-keys）
 * - 增加攻击者诊断成本（不确定为什么功能"变差"）
 * - 可通过服务端遥测分析攻击分布
 */
object EnvironmentCheck {

    private const val TAG = "EnvironmentCheck"

    /** .so 是否加载成功 */
    val isAvailable: Boolean by lazy {
        try {
            System.loadLibrary("starggle_jni")
            true
        } catch (e: UnsatisfiedLinkError) {
            AppLogger.e(TAG, "Native library not available", e)
            false
        }
    }

    // ==================== Native 接口 ====================

    /** 获取风险标志位掩码 */
    private external fun getRiskFlags(): Int

    /** 是否为模拟器 */
    private external fun isEmulator(): Boolean

    /** 是否为 Root 设备 */
    private external fun isRooted(): Boolean

    /** 获取模拟器原始分数 */
    private external fun getEmulatorScore(): Int

    /** 获取 Root 原始分数 */
    private external fun getRootScore(): Int

    /** 获取综合风险等级 (0-4) */
    private external fun getRiskLevel(): Int

    /** 重新执行环境扫描（清除缓存） */
    private external fun rescan(): Int

    // ==================== 公共 API ====================

    /** 风险等级枚举 */
    enum class RiskLevel(val code: Int, val label: String) {
        CLEAN(0, "环境干净"),
        LOW(1, "低风险"),
        MEDIUM(2, "中风险"),
        HIGH(3, "高风险"),
        CRITICAL(4, "极高风险");

        companion object {
            fun fromCode(code: Int): RiskLevel = entries.find { it.code == code } ?: CLEAN
        }
    }

    /** 环境检测综合结果 */
    data class EnvironmentResult(
        val riskLevel: RiskLevel,
        val isEmulator: Boolean,
        val isRooted: Boolean,
        val emulatorScore: Int,
        val rootScore: Int,
        val nativeAvailable: Boolean
    ) {
        /** 是否需要降级 */
        val shouldDegrade: Boolean get() = riskLevel.code >= RiskLevel.MEDIUM.code

        /** 是否需要强制在线验证 */
        val requireOnlineVerification: Boolean get() = riskLevel.code >= RiskLevel.HIGH.code
    }

    /**
     * 获取完整环境检测结果。
     * 首次调用执行完整扫描（~10-30ms 文件扫描），后续调用使用缓存。
     */
    fun evaluate(): EnvironmentResult {
        if (!isAvailable) {
            return EnvironmentResult(
                riskLevel = RiskLevel.CLEAN,
                isEmulator = false,
                isRooted = false,
                emulatorScore = 0,
                rootScore = 0,
                nativeAvailable = false
            )
        }
        return try {
            EnvironmentResult(
                riskLevel = RiskLevel.fromCode(getRiskLevel()),
                isEmulator = isEmulator(),
                isRooted = isRooted(),
                emulatorScore = getEmulatorScore(),
                rootScore = getRootScore(),
                nativeAvailable = true
            )
        } catch (e: Exception) {
            AppLogger.e(TAG, "Environment check failed", e)
            EnvironmentResult(
                riskLevel = RiskLevel.CLEAN,
                isEmulator = false, isRooted = false,
                emulatorScore = 0, rootScore = 0,
                nativeAvailable = false
            )
        }
    }

    /**
     * 重新评估环境（清除缓存，完整扫描）。
     * 用于关键操作前（如解密 API Key）的二次确认。
     */
    fun reevaluate(): EnvironmentResult {
        if (!isAvailable) return evaluate()
        return try {
            rescan()
            evaluate()
        } catch (e: Exception) {
            AppLogger.e(TAG, "Re-evaluation failed", e)
            evaluate()
        }
    }
}
