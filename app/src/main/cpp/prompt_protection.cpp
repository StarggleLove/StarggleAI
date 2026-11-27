// prompt_protection.cpp
// Phase 2 安全加固：提示词资产 XOR 加密存储 + 运行时解密
//
// 提示词以 XOR 加密 blob 形式内嵌于 .so。
// 密钥拆分为 4 个 uint64_t 片段散布在代码中，运行时组装后解密。
// 每次调用解密后立即 memset 清零，防止内存 dump 提取明文。
//
// 数据更新流程：
//   node tools/encrypt_prompts.js  →  生成 prompt_blobs.h  →  重新编译 .so
//
// 若 prompt_blobs.h 不可用（初始部署），Native 函数返回空字符串，
// Kotlin 层 PromptProtection 自动回退到 Phase 1 内联明文。

#include "jni_bridge.h"
#include <mutex>

// ==================== XOR 密钥片段（分散存储，运行时组装） ====================

namespace {
    // 每个片段 8 字节，共 32 字节密钥
    // 片段 0 — 在 anti_debug.cpp 中镜像定义，跨编译单元增加提取难度
    const uint64_t KEY_PART_0 = 0x6531676772407453ULL;  // "St@rgg1e" (LE)
    const uint64_t KEY_PART_1 = 0x334B74706D305072ULL;  // "Pr0mptK3" (LE)
    const uint64_t KEY_PART_2 = 0x746333307450726FULL;  // "yPr0t3ct" (LE → 注意第1字)
    // 片段 3 在 foreshadowing_native.cpp 中通过 extern 引用
}

// 前向声明（片段 3 定义在 foreshadowing_native.cpp）
extern const uint64_t KEY_PART_3;  // 0x23253230326E3021 = "!0n2025#" (LE)

/**
 * 组装 32 字节 XOR 密钥。
 * 4 个片段来自不同编译单元，增加了静态分析跨文件追踪的难度。
 *
 * OLLVM 标志（未来启用）：
 *   -mllvm -bcf  → 控制流伪造，插入虚假分支
 *   -mllvm -fla  → 控制流平坦化，switch-case dispatcher
 *   -mllvm -sub  → 指令替换，简单运算展开为复杂等价形式
 *   -mllvm -sobf → 字符串字面量自动加密
 */
static void assemble_key(uint8_t key[32]) {
    // 将 4 个 uint64_t 片段逐字节写入密钥数组
    // 使用 volatile 防止编译器将密钥常量优化为立即数
    volatile uint64_t parts[4];
    parts[0] = KEY_PART_0;
    parts[1] = KEY_PART_1;
    parts[2] = KEY_PART_2;
    parts[3] = KEY_PART_3;

    for (int i = 0; i < 4; i++) {
        uint64_t p = parts[i];
        // 无分支写入（DFA-resistant）
        for (int j = 0; j < 8; j++) {
            key[i * 8 + j] = static_cast<uint8_t>(p & 0xFF);
            p >>= 8;
        }
    }

    // 清除 volatile 副本
    parts[0] = parts[1] = parts[2] = parts[3] = 0;
}

// ==================== XOR 解密引擎 ====================

/**
 * XOR 解密：out[i] = cipher[i] ^ key[i % 32]
 *
 * 手动展开 4x 循环 + 密钥在循环外预计算，
 * 结构故意平铺以适配 OLLVM -fla 的平坦化。
 */
__attribute__((noinline))  // 阻止内联，保持独立函数边界
static void xor_decrypt(const uint8_t* cipher, size_t len, uint8_t* out) {
    uint8_t key[32];
    assemble_key(key);

    size_t i = 0;
    // 4x 展开：减少循环控制流特征
    for (; i + 4 <= len; i += 4) {
        out[i]     = cipher[i]     ^ key[i & 0x1F];
        out[i + 1] = cipher[i + 1] ^ key[(i + 1) & 0x1F];
        out[i + 2] = cipher[i + 2] ^ key[(i + 2) & 0x1F];
        out[i + 3] = cipher[i + 3] ^ key[(i + 3) & 0x1F];
    }
    // 尾部（0-3 字节）
    for (; i < len; i++) {
        out[i] = cipher[i] ^ key[i & 0x1F];
    }

    // 密钥用后即焚 —— 降低内存 dump 可见窗口
    secure_zero(key, 32);
}

// ==================== 提示词加密 Blob 数据 ====================

// 若工具链已生成 prompt_blobs.h，则使用预计算加密数据
// 否则使用哨兵值（0x00 首字节），Native 函数自动返回空 → Kotlin 层回退
#if __has_include("prompt_blobs.h")
    #include "prompt_blobs.h"
#else
    // 占位：prompt_blobs.h 未生成时的哨兵数据
    #define NARRATOR_CORE_LEN        0
    #define NPC_RULES_LEN            0
    #define TOOL_STATE_LEN           0
    static const uint8_t NARRATOR_CORE_CIPHER[1] = {0x00};
    static const uint8_t NPC_RULES_CIPHER[1]     = {0x00};
    static const uint8_t TOOL_STATE_CIPHER[1]    = {0x00};
#endif

// ==================== 解密 API ====================

static std::mutex g_decrypt_mutex;

/** 检查 Native 数据是否就绪（首字节非哨兵 0x00） */
static inline bool is_blob_ready(const uint8_t* blob, size_t len) {
    return blob != nullptr && len > 0 && blob[0] != 0x00;
}

/**
 * 从加密 blob 解密为 UTF-8 字符串。
 * 返回的 SecureString 在析构时自动清零。
 */
static SecureString decrypt_blob(const uint8_t* cipher, size_t len) {
    if (!is_blob_ready(cipher, len)) {
        SecureString empty(0);
        return empty;
    }
    SecureString result(len);
    xor_decrypt(cipher, len, reinterpret_cast<uint8_t*>(result.data));
    result.data[len] = '\0';
    return result;
}

// ==================== JNI 导出 ====================

extern "C" {

/**
 * 获取旁白系统核心提示词（加密存储版本）。
 * 返回空字符串 → 调用方应回退到 Kotlin Phase 1 内联明文。
 */
JNIEXPORT jstring JNICALL
Java_com_ai_stargglechat_native_PromptProtection_getNarratorSystemCoreNative(
    JNIEnv* env, jclass /* clazz */) {

    std::lock_guard<std::mutex> lock(g_decrypt_mutex);
    SecureString plain = decrypt_blob(NARRATOR_CORE_CIPHER, NARRATOR_CORE_LEN);
    if (plain.len == 0 || plain.data[0] == '\0') {
        return env->NewStringUTF("");
    }
    jstring result = env->NewStringUTF(plain.data);
    return result;
}

/**
 * 获取 NPC 规则文本（加密存储版本）。
 */
JNIEXPORT jstring JNICALL
Java_com_ai_stargglechat_native_PromptProtection_getNpcRulesNative(
    JNIEnv* env, jclass /* clazz */) {

    std::lock_guard<std::mutex> lock(g_decrypt_mutex);
    SecureString plain = decrypt_blob(NPC_RULES_CIPHER, NPC_RULES_LEN);
    if (plain.len == 0 || plain.data[0] == '\0') {
        return env->NewStringUTF("");
    }
    jstring result = env->NewStringUTF(plain.data);
    return result;
}

/**
 * 获取工具使用 + STATE 标记段（加密存储版本）。
 */
JNIEXPORT jstring JNICALL
Java_com_ai_stargglechat_native_PromptProtection_getToolAndStateSectionNative(
    JNIEnv* env, jclass /* clazz */) {

    std::lock_guard<std::mutex> lock(g_decrypt_mutex);
    SecureString plain = decrypt_blob(TOOL_STATE_CIPHER, TOOL_STATE_LEN);
    if (plain.len == 0 || plain.data[0] == '\0') {
        return env->NewStringUTF("");
    }
    jstring result = env->NewStringUTF(plain.data);
    return result;
}

} // extern "C"
