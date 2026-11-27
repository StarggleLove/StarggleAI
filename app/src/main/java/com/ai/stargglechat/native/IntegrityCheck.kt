// native/IntegrityCheck.kt
package com.ai.stargglechat.native

import com.ai.stargglechat.config.AppLogger

/**
 * APK 完整性校验桥接（Phase 3: 签名 + classes.dex 校验）。
 *
 * ## 校验项
 *
 * 1. **APK 签名校验** — Native 层通过 JNI ActivityThread →
 *    PackageManager 获取签名证书 SHA-256，比对硬编码值。
 *    检测重打包攻击。
 *
 * 2. **classes.dex 完整性** — 解析 APK（ZIP 格式），提取
 *    classes.dex 并 SHA-256 比对。检测 DEX 替换攻击。
 *
 * ## 静默降级策略
 *
 * 校验失败不崩溃，而是通过 [isCompromised] 返回状态。
 * 调用方应据此决定是否限制功能：
 * - 返回空提示词 → 用户看到"网络错误"
 * - 禁用缓存模式 → 强制在线验证
 * - 记录遥测 → 追踪破解分布
 *
 * ## 哨兵行为
 *
 * 期望值未配置（全零哨兵）时，校验跳过并始终返回 true。
 * 这确保开发阶段不受影响，Release 前替换为实际值即可生效。
 */
object IntegrityCheck {

    private const val TAG = "IntegrityCheck"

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

    /** 验证 APK 签名 */
    private external fun verifySignatureNative(): Boolean

    /** 验证 classes.dex 完整性 */
    private external fun verifyDexNative(): Boolean

    /** 获取完整性标志位（bit 0=签名, bit 1=dex） */
    private external fun getIntegrityFlags(): Int

    // ==================== 公共 API ====================

    /**
     * 验证 APK 签名是否匹配预期证书。
     * Release 构建中期望值为硬编码证书 SHA-256，
     * Debug/未配置时始终返回 true。
     */
    fun verifySignature(): Boolean {
        if (!isAvailable) {
            AppLogger.w(TAG, "Native unavailable — skipping signature check")
            return true  // 宽容模式：不阻塞正常使用
        }
        return try {
            verifySignatureNative()
        } catch (e: Exception) {
            AppLogger.e(TAG, "Signature check failed", e)
            true  // 异常时宽容
        }
    }

    /**
     * 验证 classes.dex 是否被篡改。
     */
    fun verifyDexIntegrity(): Boolean {
        if (!isAvailable) return true
        return try {
            verifyDexNative()
        } catch (e: Exception) {
            AppLogger.e(TAG, "DEX check failed", e)
            true
        }
    }

    /**
     * 综合完整性判定。
     *
     * @return true 表示至少一项校验失败（环境可能已被篡改）
     */
    fun isCompromised(): Boolean {
        if (!isAvailable) return false
        return try {
            val flags = getIntegrityFlags()
            // 0x03 = 签名 + DEX 都通过；否则判定为可能受损
            (flags and 0x03) != 0x03
        } catch (e: Exception) {
            AppLogger.e(TAG, "Integrity check error", e)
            false  // 异常时宽容
        }
    }

    /**
     * 获取详细完整性状态。
     * @return 包含各校验项状态的描述
     */
    fun getStatus(): Status {
        if (!isAvailable) return Status(nativeAvailable = false, signatureOk = true, dexOk = true)

        val flags = try { getIntegrityFlags() } catch (e: Exception) { 0x03 }
        return Status(
            nativeAvailable = true,
            signatureOk = (flags and 0x01) != 0,
            dexOk = (flags and 0x02) != 0
        )
    }

    data class Status(
        val nativeAvailable: Boolean,
        val signatureOk: Boolean,
        val dexOk: Boolean
    ) {
        val isClean: Boolean get() = nativeAvailable && signatureOk && dexOk
    }
}
