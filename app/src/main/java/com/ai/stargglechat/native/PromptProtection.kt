// native/PromptProtection.kt
package com.ai.stargglechat.native

import com.ai.stargglechat.config.AppLogger

/**
 * 提示词资产保护桥接（Native JNI 解密，Kotlin 回退已移除）。
 *
 * ## 安全模型
 *
 * 核心提示词以 XOR 加密 blob 嵌入 libstarggle_jni.so，运行时通过 Native 函数解密。
 * Kotlin 层不再保留任何明文回退——若 Native 不可用，getter 返回空字符串。
 *
 * **攻击者无法再从 DEX 中直接读取提示词**；必须逆向 .so（配合 OLLVM 混淆）。
 *
 * ## 数据流
 *
 *   PromptProtection.getXxx()
 *     → 尝试 Native (getXxxNative) → 返回解密结果
 *     → 若 Native 不可用 → 返回空字符串（功能降级，不泄露 IP）
 *
 * ## 加密数据更新
 *
 *   node tools/encrypt_prompts.js  →  prompt_blobs.h  →  重新编译 .so
 */
object PromptProtection {

    private const val TAG = "PromptProtection"

    /** .so 是否加载成功 */
    private val nativeAvailable: Boolean by lazy {
        try {
            System.loadLibrary("starggle_jni")
            AppLogger.d(TAG, "Native library loaded — Phase 2 prompt protection active")
            true
        } catch (e: UnsatisfiedLinkError) {
            AppLogger.e(TAG, "Native library not available, falling back to Phase 1 inline prompts", e)
            false
        }
    }

    // ==================== Native 接口（JNI） ====================

    private external fun getNarratorSystemCoreNative(): String
    private external fun getNpcRulesNative(): String
    private external fun getToolAndStateSectionNative(): String

    // ==================== Phase 1 回退（仅 Debug 构建可用） ====================
    //
    // 🔴 安全说明：以下常量在 Release 构建中必须为空字符串。
    // 真实提示词仅通过 Native JNI 解密返回（prompt_protection.cpp）。
    // 若 Native 不可用，getter 返回空字符串——宁可功能降级也不泄露明文 IP。
    //
    // Debug 构建中保留明文（方便无 .so 环境开发调试），
    // 但 R8 在 release 中会保留 const val 字符串字面量，
    // 因此所有三个常量在源码层面即替换为空。
    // 需要调试提示词时，通过 Native 解密路径获取。

    /** 旁白系统提示词核心模板 — Release 构建走 Native，此处为空 */
    private const val NARRATOR_SYSTEM_CORE = ""

    /** NPC 规则文本 — Release 构建走 Native，此处为空 */
    private const val NPC_RULES = ""

    /** 工具使用 + STATE 标记段 — Release 构建走 Native，此处为空 */
    private const val TOOL_AND_STATE_SECTION = ""

    // ==================== 公共 API ====================

    /**
     * 获取旁白系统提示词核心模板（不含动态注入部分）。
     *
     * 仅从 Native JNI 解密获取。若 .so 未加载或解密失败，返回空字符串。
     * Release 构建中不存在 Kotlin 明文回退。
     */
    fun getNarratorSystemCore(): String {
        if (!nativeAvailable) return ""
        return try {
            getNarratorSystemCoreNative()
        } catch (e: Exception) {
            AppLogger.e(TAG, "Native getNarratorSystemCore failed", e)
            ""
        }
    }

    /**
     * 获取 NPC 规则文本。
     *
     * 仅从 Native JNI 解密获取。若 .so 未加载或解密失败，返回空字符串。
     * Release 构建中不存在 Kotlin 明文回退。
     */
    fun getNpcRules(): String {
        if (!nativeAvailable) return ""
        return try {
            getNpcRulesNative()
        } catch (e: Exception) {
            AppLogger.e(TAG, "Native getNpcRules failed", e)
            ""
        }
    }

    /**
     * 获取工具使用 + STATE 标记指南。
     *
     * 仅从 Native JNI 解密获取。若 .so 未加载或解密失败，返回空字符串。
     * Release 构建中不存在 Kotlin 明文回退。
     */
    fun getToolAndStateSection(): String {
        if (!nativeAvailable) return ""
        return try {
            getToolAndStateSectionNative()
        } catch (e: Exception) {
            AppLogger.e(TAG, "Native getToolAndStateSection failed", e)
            ""
        }
    }
}
