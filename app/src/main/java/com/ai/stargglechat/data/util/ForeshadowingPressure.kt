// data/util/ForeshadowingPressure.kt
package com.ai.stargglechat.data.util

import com.ai.stargglechat.data.local.entity.adventure.ForeshadowingEntity
import com.ai.stargglechat.native.ForeshadowingNative

/**
 * 伏笔回收压力计算工具。
 *
 * 为每条活跃伏笔计算 0.0-10.0 的回收压力评分，并根据分数划分为三个等级：
 * - URGENT（≥6.0）：红色，应在 1-3 轮内回收
 * - ATTENTION（≥3.5）：黄色，应在 5-10 轮内回收
 * - NORMAL（<3.5）：绿色，可在合适的叙事节点自然回收
 *
 * 压力由五个维度加权计算：类型权重、年龄衰减、用户追问、链深度、最近提及距。
 * 所有权重、系数、阈值写死在 Native C++ 中（foreshadowing_native.cpp），配合 OLLVM 混淆。
 * Kotlin 层不包含任何算法细节——若 Native 不可用，返回零值结果。
 *
 * 同时提供类型窗口检查：超过对应类型的回收窗口上限仍未回收的伏笔，标记为过期。
 */
object ForeshadowingPressure {

    /** 压力计算结果 */
    data class PressureResult(
        val entity: ForeshadowingEntity,
        val pressure: Double,        // 0.0-10.0
        val tier: PressureTier,      // URGENT / ATTENTION / NORMAL
        val isExpired: Boolean = false,  // 是否超过类型回收窗口上限
        val expiredMessage: String? = null
    )

    /** 压力等级 */
    enum class PressureTier(val label: String, val emoji: String) {
        URGENT("紧迫回收", "🔴"),
        ATTENTION("关注回收", "🟡"),
        NORMAL("自然回收", "🟢")
    }

    /** 长线伏笔类型集合：回收窗口上限 ≥25 轮，慢回收、易长期占用配额 */
    private val LONG_LINE_TYPES = setOf("W-MYSTERY", "C-SECRET", "P-GROWTH")

    /** 中长线名场面伏笔类型集合：独立配额 1 条，回收窗口 25 轮，情感温度线 */
    private val MID_LINE_TYPES = setOf("M-CLIMAX")

    /** 助力类伏笔类型集合：A-ALLY 盟约长线 + A-BOON 临时机缘（势力/人脉/师承/庇护与短期环境便利） */
    private val ALLY_TYPES = setOf("A-ALLY", "A-BOON")

    /** 盟约长线助力类型集合：独立配额 1 条 + 免间距豁免 + 不因连续未提及移除（蛰伏期允许） */
    private val ALLIANCE_TYPES = setOf("A-ALLY")

    /**
     * 金手指来历线类型集合：A-GOLD 仅代码侧注册（导演 B 禁用 foreshadowing_set 埋设，防双注册）。
     * 独立单槽 ≤1、免全局间距、无自动 FADE 窗口——来历线由代码侧按揭露进度 RESOLVED，不参与配额竞争。
     */
    private val GOLDEN_FINGER_TYPES = setOf("A-GOLD")

    /**
     * 判断是否为长线伏笔。
     *
     * 长线伏笔（W-MYSTERY/C-SECRET/P-GROWTH）回收窗口 ≥25 轮，回收极慢，
     * 需与普通伏笔（E-THREAT/R-TENSION/I-CLUE，回收窗口 ≤20 轮）独立配额，
     * 防止长线伏笔垄断全部容量导致短节奏钩子无法埋下/回收。
     */
    fun isLongLineType(foreshadowType: String): Boolean =
        foreshadowType in LONG_LINE_TYPES

    /**
     * 判断是否为中长线名场面伏笔（M-CLIMAX）。
     *
     * 名场面伏笔独立配额 1 条，不与长线/普通竞争容量：
     * 埋下即持续为剧情预告供给情感温度，回收时按名场面公式一次性兑现。
     */
    fun isMidLineType(foreshadowType: String): Boolean =
        foreshadowType in MID_LINE_TYPES

    /**
     * 判断是否为助力类伏笔（A-ALLY 盟约长线 / A-BOON 临时机缘）。
     * 用于类型标签渲染（·盟约/·机缘）与 C 侧蛰伏例外识别；配额与间距豁免判定用 [isAllianceType]。
     */
    fun isAllyType(foreshadowType: String): Boolean =
        foreshadowType in ALLY_TYPES

    /**
     * 判断是否为盟约长线助力伏笔（A-ALLY）。
     *
     * 盟约线独立配额 1 条、免全局间距（新势力入场当轮常已埋威胁伏笔，不豁免则
     * 「前2-3轮默认埋1条助力」在首轮即被静默拦截）、蛰伏期不因连续未提及移除。
     * A-BOON（临时机缘）不享此语义：计入普通池、按普通规则移除。
     */
    fun isAllianceType(foreshadowType: String): Boolean =
        foreshadowType in ALLIANCE_TYPES

    /**
     * 判断是否为金手指来历线伏笔（A-GOLD）。
     *
     * 金手指来历线独立单槽 ≤1（常态唯一：room 级仅一条金手指线）、免全局间距（代码侧注册
     * 不占导演埋设名额）、不设自动 FADE 窗口（null）——来历线只在回收时由代码侧推进揭露进度，
     * 终层揭露后 RESOLVED，永不错误失效。
     */
    fun isGoldenFingerType(foreshadowType: String): Boolean =
        foreshadowType in GOLDEN_FINGER_TYPES

    /** 各类型的回收窗口上限（单位：轮次），超过此上限即为过期 */
    fun typeWindowMax(foreshadowType: String): Int? {
        return when (foreshadowType) {
            "E-THREAT" -> 8
            "R-TENSION" -> 15
            "C-SECRET" -> 30
            "I-CLUE" -> 20
            "W-MYSTERY" -> 50
            "P-GROWTH" -> 25
            "M-CLIMAX" -> 25
            "A-ALLY" -> 30
            "A-BOON" -> 10
            // 金手指来历线：null=永不自动 FADE（有意为之）——来历线只随回收逐层揭露，
            // 由代码侧在终层揭露时 RESOLVED，绝不因窗口超限被误判失效
            "A-GOLD" -> null
            else -> null  // 未知类型不设窗口
        }
    }

    /** 各类型的窗口上限文案 */
    fun typeWindowLabel(foreshadowType: String): String {
        return when (foreshadowType) {
            "E-THREAT" -> "8轮"
            "R-TENSION" -> "15轮"
            "C-SECRET" -> "30轮"
            "I-CLUE" -> "20轮"
            "W-MYSTERY" -> "50轮"
            "P-GROWTH" -> "25轮"
            "M-CLIMAX" -> "25轮"
            "A-ALLY" -> "30轮"
            "A-BOON" -> "10轮"
            "A-GOLD" -> "逐层"   // 无窗口上限：按回收逐层揭露，代码侧终层 RESOLVED
            else -> "未知"
        }
    }

    /**
     * 计算单条伏笔的回收压力。
     *
     * ## 安全模型
     *
     * 权重参数全部写死在 Native C++ 中（foreshadowing_native.cpp），配合 OLLVM 混淆。
     * Kotlin 层不再包含任何算法细节——若 Native 不可用，返回零值结果而非泄露 IP。
     *
     * @param entity 伏笔实体
     * @param currentRound 当前轮次序号
     * @return 压力计算结果
     */
    fun calculate(entity: ForeshadowingEntity, currentRound: Long): PressureResult {
        // Native 优先：所有权重写死在 .so 中
        if (ForeshadowingNative.isAvailable) {
            return calculateNative(entity, currentRound)
        }
        // Release 构建：Native 不可用时返回零值，不泄露算法细节
        return calculateZeroed(entity, currentRound)
    }

    /** Phase 2 Native 路径 */
    private fun calculateNative(entity: ForeshadowingEntity, currentRound: Long): PressureResult {
        val pressure = ForeshadowingNative.calculatePressure(
            foreshadowType = entity.foreshadowType,
            plantedRound = entity.plantedRound,
            attentionCount = entity.attentionCount,
            hasParentChain = entity.parentForeshadowId != null,
            lastReferencedRound = entity.lastReferencedRound ?: -1L,
            currentRound = currentRound
        )
        val tierOrdinal = ForeshadowingNative.getPressureTier(pressure)
        val tier = when (tierOrdinal) {
            2 -> PressureTier.URGENT
            1 -> PressureTier.ATTENTION
            else -> PressureTier.NORMAL
        }
        val maxWindow = typeWindowMax(entity.foreshadowType)
        val age = (currentRound - entity.plantedRound).coerceAtLeast(0)
        val isExpired = maxWindow != null && age > maxWindow
        val expiredMessage = if (isExpired) {
            "超过${typeWindowLabel(entity.foreshadowType)}回收窗口上限（已埋${age}轮）"
        } else null

        // 过期伏笔强制降级：即使 Native 算出高压力，过期了也不进入 URGENT/ATTENTION 区
        val effectiveTier = if (isExpired) PressureTier.NORMAL else tier
        val effectivePressure = if (isExpired) pressure.coerceAtMost(2.9) else pressure

        return PressureResult(
            entity = entity,
            pressure = effectivePressure,
            tier = effectiveTier,
            isExpired = isExpired,
            expiredMessage = expiredMessage
        )
    }

    /**
     * Native 不可用时的零值回退。
     *
     * 🔴 安全：此函数不含任何算法权重、系数或阈值。
     * 真实算法仅存在于 Native C++ 中（foreshadowing_native.cpp）。
     * 攻击者从 DEX 中只能看到这个空壳。
     */
    private fun calculateZeroed(entity: ForeshadowingEntity, currentRound: Long): PressureResult {
        val age = (currentRound - entity.plantedRound).coerceAtLeast(0)
        val maxWindow = typeWindowMax(entity.foreshadowType)
        val isExpired = maxWindow != null && age > maxWindow
        val expiredMessage = if (isExpired) {
            "超过${typeWindowLabel(entity.foreshadowType)}回收窗口上限（已埋${age}轮）"
        } else null

        return PressureResult(
            entity = entity,
            pressure = 0.0,
            tier = PressureTier.NORMAL,
            isExpired = isExpired,
            expiredMessage = expiredMessage
        )
    }

    /**
     * 批量计算所有活跃伏笔的压力，并按压力降序排序。
     */
    fun calculateAll(
        entities: List<ForeshadowingEntity>,
        currentRound: Long
    ): List<PressureResult> {
        return entities.map { calculate(it, currentRound) }.sortedByDescending { it.pressure }
    }
}
