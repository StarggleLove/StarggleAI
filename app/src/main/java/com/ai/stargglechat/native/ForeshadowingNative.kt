// native/ForeshadowingNative.kt
package com.ai.stargglechat.native

import com.ai.stargglechat.config.AppLogger

/**
 * 伏笔压力算法 Native 桥接（Phase 2: C++ 下沉）。
 *
 * 将 ForeshadowingPressure 的五维加权公式下沉到 libstarggle_jni.so。
 * 权重、阈值等核心参数全部写死在 C++ 中，配合 OLLVM 混淆后极难逆向。
 *
 * 若 .so 不可用，调用方应回退到纯 Kotlin 实现（ForeshadowingPressure 对象）。
 *
 * ## 使用方式
 *
 * ```kotlin
 * val pressure = ForeshadowingNative.calculatePressure(
 *     foreshadowType = "E-THREAT",
 *     plantedRound = 100L,
 *     attentionCount = 2,
 *     hasParentChain = false,
 *     lastReferencedRound = 105L,
 *     currentRound = 110L
 * )
 * ```
 */
object ForeshadowingNative {

    private const val TAG = "ForeshadowingNative"

    /** .so 是否加载成功 */
    val isAvailable: Boolean by lazy {
        try {
            System.loadLibrary("starggle_jni")
            AppLogger.d(TAG, "Native library loaded — ForeshadowingNative active")
            true
        } catch (e: UnsatisfiedLinkError) {
            AppLogger.e(TAG, "Native library not available, use Kotlin fallback", e)
            false
        }
    }

    // ==================== Native 接口 ====================

    /**
     * 计算单条伏笔的回收压力（0.0-10.0）。
     *
     * @param foreshadowType      伏笔类型（E-THREAT / R-TENSION / C-SECRET / I-CLUE / W-MYSTERY / P-GROWTH / M-CLIMAX，未知类型走默认权重）
     * @param plantedRound        种植轮次序号
     * @param attentionCount      用户追问次数
     * @param hasParentChain      是否有父伏笔（链深度加成）
     * @param lastReferencedRound 最近被提及的轮次（-1 表示从未被提及）
     * @param currentRound        当前轮次序号
     * @return 压力值 0.0-10.0
     */
    external fun calculatePressure(
        foreshadowType: String,
        plantedRound: Long,
        attentionCount: Int,
        hasParentChain: Boolean,
        lastReferencedRound: Long,
        currentRound: Long
    ): Double

    /**
     * 检查伏笔是否超过类型回收窗口。
     *
     * @param foreshadowType 伏笔类型
     * @param plantedRound   种植轮次
     * @param currentRound   当前轮次
     * @return true = 已过期，false = 未过期
     */
    external fun isExpired(
        foreshadowType: String,
        plantedRound: Long,
        currentRound: Long
    ): Boolean

    /**
     * 根据压力值判定等级。
     *
     * @param pressure 压力值 [0.0, 10.0]
     * @return 0 = NORMAL (< 3.5), 1 = ATTENTION (3.5-5.99), 2 = URGENT (>= 6.0)
     */
    external fun getPressureTier(pressure: Double): Int
}
