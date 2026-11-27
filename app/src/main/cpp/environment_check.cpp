// environment_check.cpp
// Phase 3 安全加固：运行时环境检测
//
// 模拟器检测（5 项特征）：
//   1. ro.kernel.qemu = "1"
//   2. ro.hardware = "goldfish" / "ranchu" / "vbox86"
//   3. /dev/socket/qemud 或 /dev/qemu_pipe 存在
//   4. ro.product.manufacturer 含有 "Genymotion" / "unknown"
//   5. ro.build.tags 含有 "test-keys"（非官方签名）
//
// Root 检测（5 项特征）：
//   1. su 二进制存在于已知路径
//   2. Superuser.apk / Magisk 文件存在
//   3. /system/app/Superuser.apk 存在
//   4. ro.build.tags 含有 "test-keys"
//   5. /data/local/tmp 可写或已含 busybox
//
// 策略：不阻止运行，而是通过位掩码返回到 Kotlin 层，
//       由业务逻辑决定降级策略（例如禁用缓存、强制在线验证）。

#include "jni_bridge.h"
#include <sys/system_properties.h>
#include <unistd.h>
#include <fcntl.h>
#include <cstdlib>
#include <pthread.h>

// ==================== 环境检测结果位掩码 ====================

#define ENV_CLEAN              0x0000
#define ENV_EMULATOR           0x0001
#define ENV_ROOTED             0x0002
#define ENV_FRIDA_DETECTED     0x0004
#define ENV_XPOSED_DETECTED    0x0008
#define ENV_HOOKFRAME_DETECTED 0x0010
#define ENV_DEVELOPER_MODE     0x0020
#define ENV_SUSPICIOUS_PROPS   0x0040
#define ENV_SELINUX_PERMISSIVE 0x0080

// ==================== 系统属性读取 ====================

/**
 * 安全读取 Android 系统属性。
 * 使用 NDK __system_property_get 而非 popen("getprop")。
 */
static bool get_prop(const char* name, char* buf, size_t buf_size) {
    if (name == nullptr || buf == nullptr) return false;
    int len = __system_property_get(name, buf);
    return (len > 0 && len < (int)buf_size);
}

/** 检查属性值是否包含指定子串 */
static bool prop_contains(const char* name, const char* substr) {
    char buf[PROP_VALUE_MAX];
    if (!get_prop(name, buf, sizeof(buf))) return false;
    // 简陋 strstr
    const char* p = buf;
    while (*p) {
        const char* a = p;
        const char* b = substr;
        while (*a && *b && *a == *b) { a++; b++; }
        if (*b == '\0') return true;
        p++;
    }
    return false;
}

/** 检查属性值是否等于指定字符串 */
static bool prop_equals(const char* name, const char* expected) {
    char buf[PROP_VALUE_MAX];
    if (!get_prop(name, buf, sizeof(buf))) return false;
    const char* a = buf;
    const char* b = expected;
    while (*a && *b && *a == *b) { a++; b++; }
    return (*a == '\0' && *b == '\0');
}

// ==================== 模拟器检测 ====================

static int detect_emulator() {
    int score = 0;

    // 1. ro.kernel.qemu = "1"
    if (prop_equals("ro.kernel.qemu", "1")) score += 3;

    // 2. ro.hardware 匹配已知模拟器
    if (prop_equals("ro.hardware", "goldfish")) score += 3;
    if (prop_equals("ro.hardware", "ranchu")) score += 3;
    if (prop_equals("ro.hardware", "vbox86")) score += 2;

    // 3. QEMU 管道文件
    if (access("/dev/socket/qemud", F_OK) == 0) score += 2;
    if (access("/dev/qemu_pipe", F_OK) == 0) score += 2;

    // 4. 制造商特征
    if (prop_contains("ro.product.manufacturer", "Genymotion")) score += 3;
    if (prop_contains("ro.product.manufacturer", "unknown")) score += 1;

    // 5. 构建标签含 "test-keys"（模拟器通用特征）
    if (prop_contains("ro.build.tags", "test-keys")) score += 1;

    // 6. 品牌/型号特征
    if (prop_contains("ro.product.brand", "generic")) score += 1;
    if (prop_contains("ro.product.model", "sdk")) score += 1;
    if (prop_contains("ro.product.model", "google_sdk")) score += 1;
    if (prop_contains("ro.product.model", "Emulator")) score += 2;
    if (prop_contains("ro.product.device", "generic")) score += 1;

    // 7. 常见模拟器文件
    if (access("/system/lib/libc_malloc_debug_qemu.so", F_OK) == 0) score += 2;
    if (access("/sys/qemu_trace", F_OK) == 0) score += 2;

    return score;
}

// ==================== Root 检测 ====================

static int detect_root() {
    int score = 0;

    // 1. su 二进制搜索
    const char* su_paths[] = {
        "/system/bin/su", "/system/xbin/su",
        "/sbin/su", "/system/sbin/su",
        "/vendor/bin/su", "/data/local/su",
        "/data/local/bin/su", "/data/local/xbin/su",
        "/system/sd/xbin/su", "/system/bin/failsafe/su",
        "/su/bin/su", "/magisk/.core/bin/su",
        nullptr
    };
    for (int i = 0; su_paths[i] != nullptr; i++) {
        if (access(su_paths[i], F_OK) == 0) { score += 3; break; }
    }

    // 2. Magisk 检测
    if (access("/sbin/magisk", F_OK) == 0) score += 3;
    if (access("/data/adb/magisk", F_OK) == 0) score += 2;
    if (access("/cache/magisk.log", F_OK) == 0) score += 1;
    if (access("/data/adb/modules", F_OK) == 0) score += 1;
    if (access("/dev/.magisk", F_OK) == 0) score += 1;

    // 3. SuperSU / Superuser
    if (access("/system/app/Superuser.apk", F_OK) == 0) score += 2;
    if (access("/system/app/SuperSU.apk", F_OK) == 0) score += 2;
    if (access("/data/app/com.noshufou.android.su", F_OK) == 0) score += 2;
    if (access("/system/etc/init.d/99SuperSUDaemon", F_OK) == 0) score += 2;

    // 4. Root 管理应用（包目录，不代表已安装但高度可疑）
    if (access("/data/data/com.topjohnwu.magisk", F_OK) == 0) score += 1;
    if (access("/data/data/eu.chainfire.supersu", F_OK) == 0) score += 1;

    // 5. busybox（Root 设备常见）
    if (access("/system/xbin/busybox", F_OK) == 0) score += 1;
    if (access("/data/local/busybox", F_OK) == 0) score += 1;

    // 6. test-keys 构建（说明是非官方 ROM → 很可能 Root）
    if (prop_contains("ro.build.tags", "test-keys")) score += 1;

    // 7. ro.debuggable = "1"
    if (prop_equals("ro.debuggable", "1")) score += 1;

    // 8. ro.secure = "0"（极度可疑）
    if (prop_equals("ro.secure", "0")) score += 2;

    // 9. SELinux Permissive
    if (prop_contains("ro.build.selinux", "0")) score += 1;

    return score;
}

// ==================== Xposed 框架检测 ====================

static bool detect_xposed() {
    // ClassLoader 堆栈中的 Xposed 特征
    // （在 JNI 层无法直接访问 ClassLoader，通过文件/属性检测近似）

    // Xposed 文件
    if (access("/data/data/de.robv.android.xposed.installer", F_OK) == 0) return true;
    if (access("/data/data/org.meowcat.edxposed.manager", F_OK) == 0) return true;
    if (access("/system/framework/XposedBridge.jar", F_OK) == 0) return true;
    if (access("/data/local/tmp/xposed", F_OK) == 0) return true;

    return false;
}

// ==================== 开发者模式检测 ====================

static bool detect_developer_mode() {
    // ADB 开启检测（通过属性）
    if (prop_equals("init.svc.adbd", "running")) return true;

    // ro.debuggable 或 ro.secure 组合判断
    if (prop_equals("ro.debuggable", "1") && prop_equals("ro.secure", "0")) return true;

    return false;
}

// ==================== 综合环境评估 ====================

/** 缓存检测结果（后台线程首轮后不再重复执行重量级文件扫描） */
static volatile int  g_env_flags     = -1;
static volatile int  g_emulator_score = 0;
static volatile int  g_root_score     = 0;
static pthread_mutex_t g_env_mutex = PTHREAD_MUTEX_INITIALIZER;

/**
 * 执行完整环境扫描（一次性）。
 * 文件系统扫描开销约 10-30ms，建议在 .so 加载时执行一次后缓存。
 */
__attribute__((noinline))
static void perform_full_scan() {
    pthread_mutex_lock(&g_env_mutex);

    if (g_env_flags >= 0) {
        // 已扫描过，释放锁后返回
        pthread_mutex_unlock(&g_env_mutex);
        return;
    }

    int flags = ENV_CLEAN;

    // 模拟器检测
    int emu_score = detect_emulator();
    g_emulator_score = emu_score;
    if (emu_score >= 4) {        // 阈值：≥4 分判定为模拟器
        flags |= ENV_EMULATOR;
    }

    // Root 检测
    int root_score = detect_root();
    g_root_score = root_score;
    if (root_score >= 3) {       // 阈值：≥3 分判定为 Root
        flags |= ENV_ROOTED;
    }

    // Xposed 检测
    if (detect_xposed()) {
        flags |= ENV_XPOSED_DETECTED;
    }

    // 开发者模式
    if (detect_developer_mode()) {
        flags |= ENV_DEVELOPER_MODE;
    }

    // 可疑系统属性综合
    if (prop_contains("ro.build.tags", "test-keys") ||
        prop_equals("ro.debuggable", "1") ||
        prop_equals("ro.secure", "0")) {
        flags |= ENV_SUSPICIOUS_PROPS;
    }

    // SELinux 状态
    if (prop_contains("ro.build.selinux", "0")) {
        flags |= ENV_SELINUX_PERMISSIVE;
    }

    g_env_flags = flags;
    pthread_mutex_unlock(&g_env_mutex);
}

// ==================== .so 加载时自动扫描 ====================

__attribute__((constructor))
static void auto_env_scan() {
    // 注意：__system_property_get 在 constructor 阶段已可用
    // （它不依赖 JNI，直接通过 ANDROID_PROPERTY_WORKSPACE 环境变量工作）
    perform_full_scan();
}

// ==================== JNI 导出 ====================

extern "C" {

/**
 * 获取环境风险位掩码。
 *
 * 返回值的每位含义：
 *   0x01 — 模拟器
 *   0x02 — Root
 *   0x04 — Frida（由 anti_debug.cpp 动态注入）
 *   0x08 — Xposed
 *   0x10 — Hook 框架（预留）
 *   0x20 — 开发者模式
 *   0x40 — 可疑系统属性
 *   0x80 — SELinux Permissive
 *
 * 返回 0x00 表示环境干净。
 */
JNIEXPORT jint JNICALL
Java_com_ai_stargglechat_native_EnvironmentCheck_getRiskFlags(
    JNIEnv* /* env */, jclass /* clazz */) {
    // 确保已完成扫描（通常 constructor 已执行，但防御性确保）
    if (g_env_flags < 0) perform_full_scan();
    return (jint)g_env_flags;
}

/**
 * 检查是否为模拟器环境。
 * 在 getRiskFlags() 基础上提供便捷布尔查询。
 */
JNIEXPORT jboolean JNICALL
Java_com_ai_stargglechat_native_EnvironmentCheck_isEmulator(
    JNIEnv* /* env */, jclass /* clazz */) {
    if (g_env_flags < 0) perform_full_scan();
    return (g_env_flags & ENV_EMULATOR) ? JNI_TRUE : JNI_FALSE;
}

/**
 * 检查是否为 Root 设备。
 */
JNIEXPORT jboolean JNICALL
Java_com_ai_stargglechat_native_EnvironmentCheck_isRooted(
    JNIEnv* /* env */, jclass /* clazz */) {
    if (g_env_flags < 0) perform_full_scan();
    return (g_env_flags & ENV_ROOTED) ? JNI_TRUE : JNI_FALSE;
}

/**
 * 获取模拟器检测原始分数（0-20+）。
 * 可用于实现自定义阈值策略。
 */
JNIEXPORT jint JNICALL
Java_com_ai_stargglechat_native_EnvironmentCheck_getEmulatorScore(
    JNIEnv* /* env */, jclass /* clazz */) {
    if (g_env_flags < 0) perform_full_scan();
    return (jint)g_emulator_score;
}

/**
 * 获取 Root 检测原始分数（0-20+）。
 */
JNIEXPORT jint JNICALL
Java_com_ai_stargglechat_native_EnvironmentCheck_getRootScore(
    JNIEnv* /* env */, jclass /* clazz */) {
    if (g_env_flags < 0) perform_full_scan();
    return (jint)g_root_score;
}

/**
 * 风险等级（便于 Kotlin 层直接 switch）。
 *   0 = CLEAN    — 环境干净
 *   1 = LOW      — 单个低风险特征（如 test-keys）
 *   2 = MEDIUM   — 模拟器 或 开发者模式
 *   3 = HIGH     — Root 设备
 *   4 = CRITICAL — Root + 模拟器 或 Xposed 框架
 */
JNIEXPORT jint JNICALL
Java_com_ai_stargglechat_native_EnvironmentCheck_getRiskLevel(
    JNIEnv* /* env */, jclass /* clazz */) {
    if (g_env_flags < 0) perform_full_scan();
    int f = g_env_flags;

    if (f & ENV_XPOSED_DETECTED)  return 4;
    if ((f & ENV_EMULATOR) && (f & ENV_ROOTED)) return 4;
    if (f & ENV_ROOTED)           return 3;
    if (f & ENV_EMULATOR)         return 2;
    if (f & ENV_DEVELOPER_MODE)   return 2;
    if (f & ENV_SUSPICIOUS_PROPS) return 1;
    return 0;
}

/**
 * 重新执行环境扫描（清除缓存）。
 * 用于关键操作前的二次确认（例如解密 API Key 前）。
 */
JNIEXPORT jint JNICALL
Java_com_ai_stargglechat_native_EnvironmentCheck_rescan(
    JNIEnv* /* env */, jclass /* clazz */) {
    g_env_flags = -1;
    g_emulator_score = 0;
    g_root_score = 0;
    perform_full_scan();
    return (jint)g_env_flags;
}

} // extern "C"
