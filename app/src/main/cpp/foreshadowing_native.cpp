// foreshadowing_native.cpp
// Phase 2 安全加固：伏笔压力算法 Native 下沉
//
// 将 ForeshadowingPressure.calculate() 的五维加权公式下沉到 C++。
// 权重参数、阈值全部写死在 .so 中，配合 OLLVM 混淆后极难提取和篡改。

#include "jni_bridge.h"
#include <cmath>

// ==================== XOR 密钥片段 3（跨编译单元引用） ====================

extern "C" const uint64_t KEY_PART_3 = 0x23253230326E3021ULL;  // "!0n2025#" (LE)

// ==================== 压力权重常量（核心 IP — 不可修改） ====================

namespace foreshadowing {

    // 类型基础权重（对应 ForeshadowingPressure.kt typeWeight）
    struct TypeWeight { const char* type; double weight; };

    static const TypeWeight TYPE_WEIGHTS[] = {
        {"E-THREAT",   3.0},
        {"R-TENSION",  1.5},
        {"C-SECRET",   1.0},
        {"I-CLUE",     0.8},
        {"W-MYSTERY",  0.7},
        {"P-GROWTH",   0.6},
        {nullptr,      1.0}  // 未知类型默认
    };
    static const int TYPE_WEIGHTS_LEN = sizeof(TYPE_WEIGHTS) / sizeof(TYPE_WEIGHTS[0]);

    // 回收窗口上限（轮次）
    struct TypeWindow { const char* type; int maxRounds; };

    static const TypeWindow TYPE_WINDOWS[] = {
        {"E-THREAT",    8},
        {"R-TENSION",  15},
        {"C-SECRET",   30},
        {"I-CLUE",     20},
        {"W-MYSTERY",  50},
        {"P-GROWTH",   25},
        {nullptr,      -1}  // 未知类型不设窗口
    };

    // 对数衰减系数
    const double LOG_DECAY_FACTOR = 1.5;
    // 用户追问每次 +2.0
    const double ATTENTION_PER_COUNT = 2.0;
    // 链深度加成
    const double CHAIN_DEPTH_BONUS = 0.5;
    // 最近提及阈值
    const int LAST_REF_THRESHOLD_1 = 10;
    const int LAST_REF_THRESHOLD_2 = 20;
    const double LAST_REF_BONUS_1 = 1.0;
    const double LAST_REF_BONUS_2 = 2.0;
    // 压力上限
    const double PRESSURE_MAX = 10.0;
    // 等级阈值
    const double URGENT_THRESHOLD = 6.0;
    const double ATTENTION_THRESHOLD = 3.5;

    /**
     * 获取类型基础权重。
     * 遍历 TYPE_WEIGHTS 表查找匹配类型，未找到返回默认 1.0。
     */
    double get_type_weight(const char* foreshadowType) {
        if (foreshadowType == nullptr) return 1.0;
        for (int i = 0; TYPE_WEIGHTS[i].type != nullptr; i++) {
            // 简陋 strcmp（避免引入 <cstring> 带来的符号特征）
            const char* a = foreshadowType;
            const char* b = TYPE_WEIGHTS[i].type;
            bool match = true;
            while (*a && *b) {
                if (*a != *b) { match = false; break; }
                a++; b++;
            }
            if (match && *a == '\0' && *b == '\0') {
                return TYPE_WEIGHTS[i].weight;
            }
        }
        return TYPE_WEIGHTS[TYPE_WEIGHTS_LEN - 1].weight;
    }

    int get_type_window(const char* foreshadowType) {
        if (foreshadowType == nullptr) return -1;
        for (int i = 0; TYPE_WINDOWS[i].type != nullptr; i++) {
            const char* a = foreshadowType;
            const char* b = TYPE_WINDOWS[i].type;
            bool match = true;
            while (*a && *b) {
                if (*a != *b) { match = false; break; }
                a++; b++;
            }
            if (match && *a == '\0' && *b == '\0') {
                return TYPE_WINDOWS[i].maxRounds;
            }
        }
        return -1;
    }

} // namespace foreshadowing

// ==================== 压力计算核心 ====================

/**
 * 计算单条伏笔的回收压力（0.0-10.0）。
 *
 * 五维加权公式（与 ForeshadowingPressure.kt 完全等价）：
 *   pressure = typeWeight
 *            + log2(age + 2) * 1.5
 *            + attentionCount * 2.0
 *            + (parentForeshadowId != null ? 0.5 : 0)
 *            + (lastRefAge > 20 ? 2.0 : lastRefAge > 10 ? 1.0 : 0)
 *
 * @param foreshadowType      伏笔类型（E-THREAT/R-TENSION/...）
 * @param plantedRound        种植轮次
 * @param attentionCount      用户追问次数
 * @param hasParentChain      是否有父伏笔（链深度加成）
 * @param lastReferencedRound 最近被提及的轮次（-1 表示从未提及）
 * @param currentRound        当前轮次序号
 * @return 压力值 [0.0, 10.0]
 */
__attribute__((noinline))
static double calculate_pressure(
    const char* foreshadowType,
    int64_t plantedRound,
    int attentionCount,
    bool hasParentChain,
    int64_t lastReferencedRound,
    int64_t currentRound
) {
    double pressure = 0.0;

    // 维度 1：类型基础权重
    pressure += foreshadowing::get_type_weight(foreshadowType);

    // 维度 2：年龄对数衰减
    int64_t age = currentRound - plantedRound;
    if (age < 0) age = 0;
    pressure += log2(static_cast<double>(age) + 2.0) * foreshadowing::LOG_DECAY_FACTOR;

    // 维度 3：用户追问
    pressure += static_cast<double>(attentionCount) * foreshadowing::ATTENTION_PER_COUNT;

    // 维度 4：链深度
    if (hasParentChain) {
        pressure += foreshadowing::CHAIN_DEPTH_BONUS;
    }

    // 维度 5：最近提及距今
    int64_t lastRefAge;
    if (lastReferencedRound < 0) {
        lastRefAge = age;  // 从未提及 → 从种植轮起算
    } else {
        lastRefAge = currentRound - lastReferencedRound;
    }
    if (lastRefAge > foreshadowing::LAST_REF_THRESHOLD_2) {
        pressure += foreshadowing::LAST_REF_BONUS_2;
    } else if (lastRefAge > foreshadowing::LAST_REF_THRESHOLD_1) {
        pressure += foreshadowing::LAST_REF_BONUS_1;
    }

    // 夹紧到 [0, 10]
    if (pressure < 0.0) pressure = 0.0;
    if (pressure > foreshadowing::PRESSURE_MAX) pressure = foreshadowing::PRESSURE_MAX;

    return pressure;
}

// ==================== JNI 导出 ====================

extern "C" {

/**
 * Native 伏笔压力计算。
 *
 * 参数：
 *   foreshadowType      — jstring：伏笔类型
 *   plantedRound        — jlong：种植轮次
 *   attentionCount      — jint：追问次数
 *   hasParentChain      — jboolean：是否有父伏笔
 *   lastReferencedRound — jlong：最近提及轮次（-1 = 从未）
 *   currentRound        — jlong：当前轮次
 *
 * 返回：
 *   jdouble：压力值 0.0-10.0
 */
JNIEXPORT jdouble JNICALL
Java_com_ai_stargglechat_native_ForeshadowingNative_calculatePressure(
    JNIEnv* env, jclass /* clazz */,
    jstring foreshadowType,
    jlong plantedRound,
    jint attentionCount,
    jboolean hasParentChain,
    jlong lastReferencedRound,
    jlong currentRound
) {
    const char* typeStr = env->GetStringUTFChars(foreshadowType, nullptr);
    if (typeStr == nullptr) return 0.0;

    double result = calculate_pressure(
        typeStr, plantedRound, attentionCount,
        hasParentChain == JNI_TRUE,
        lastReferencedRound, currentRound
    );

    env->ReleaseStringUTFChars(foreshadowType, typeStr);
    return result;
}

/**
 * 检查伏笔是否超过类型回收窗口。
 *
 * 返回：
 *   jboolean：JNI_TRUE = 已过期
 */
JNIEXPORT jboolean JNICALL
Java_com_ai_stargglechat_native_ForeshadowingNative_isExpired(
    JNIEnv* env, jclass /* clazz */,
    jstring foreshadowType,
    jlong plantedRound,
    jlong currentRound
) {
    const char* typeStr = env->GetStringUTFChars(foreshadowType, nullptr);
    if (typeStr == nullptr) return JNI_FALSE;

    int maxWindow = foreshadowing::get_type_window(typeStr);
    env->ReleaseStringUTFChars(foreshadowType, typeStr);

    if (maxWindow < 0) return JNI_FALSE;  // 未知类型不设窗口

    int64_t age = currentRound - plantedRound;
    return (age > maxWindow) ? JNI_TRUE : JNI_FALSE;
}

/**
 * Native 压力等级判定。
 *
 * 返回：
 *   0 = NORMAL (< 3.5)
 *   1 = ATTENTION (3.5-5.99)
 *   2 = URGENT (>= 6.0)
 */
JNIEXPORT jint JNICALL
Java_com_ai_stargglechat_native_ForeshadowingNative_getPressureTier(
    JNIEnv* /* env */, jclass /* clazz */,
    jdouble pressure
) {
    if (pressure >= foreshadowing::URGENT_THRESHOLD) return 2;
    if (pressure >= foreshadowing::ATTENTION_THRESHOLD) return 1;
    return 0;
}

} // extern "C"
