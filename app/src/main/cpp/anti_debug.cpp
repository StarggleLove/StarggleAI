// anti_debug.cpp
// Phase 2 安全加固：反调试检测
//
// 三层防护：
//   1. ptrace(PTRACE_TRACEME) — 进程只能被 trace 一次，抢先自 trace
//   2. /proc/self/status TracerPid 轮询 — 后台线程周期检查
//   3. /proc/self/maps Frida 扫描 — 检测内存映射中的 frida/gadget
//
// 仅在 Release 构建中启用。Debug 模式下由 Kotlin 层 BuildConfig.DEBUG 开关控制。

#include "jni_bridge.h"
#include <unistd.h>
#include <pthread.h>
#include <sys/ptrace.h>
#include <fcntl.h>
#include <dlfcn.h>
#include <cstdlib>

// ==================== Ptrace 自 Trace ====================

/**
 * ptrace(PTRACE_TRACEME, 0, 0, 0)
 *
 * Linux 规则：一个进程最多只能被一个 tracer 附加。
 * 我们在进程启动时主动 ptrace 自己，这样调试器就无法再附加。
 *
 * 注意：某些 ROM 可能禁用 ptrace，返回 -1 不应视为失败。
 */
__attribute__((constructor))  // 在 .so 加载时自动执行（早于 JNI_OnLoad）
static void anti_ptrace_traceme() {
    // 使用 dlopen/dlsym 动态获取 ptrace，避免静态导入被轻易 hook
    typedef long (*ptrace_t)(int, pid_t, void*, void*);
    ptrace_t ptrace_fn = reinterpret_cast<ptrace_t>(dlsym(RTLD_DEFAULT, "ptrace"));
    if (ptrace_fn != nullptr) {
        ptrace_fn(PTRACE_TRACEME, 0, nullptr, nullptr);
    }
}

// ==================== TracerPid 检查 ====================

/**
 * 读取 /proc/self/status 中的 TracerPid 字段。
 * 返回 TracerPid 值，读取失败返回 -1。
 */
static int read_tracer_pid() {
    int fd = open("/proc/self/status", O_RDONLY);
    if (fd < 0) return -1;

    char buf[1024];
    ssize_t n = read(fd, buf, sizeof(buf) - 1);
    close(fd);

    if (n <= 0) return -1;
    buf[n] = '\0';

    // 搜索 "TracerPid:\t" 并解析其值
    const char* key = "TracerPid:\t";
    char* pos = strstr(buf, key);
    if (pos == nullptr) return -1;

    int tracerPid = atoi(pos + strlen(key));
    return tracerPid;
}

// ==================== Frida 检测 ====================

/**
 * 扫描 /proc/self/maps 中的 Frida 特征字符串。
 * 检测到 frida / gadget / gum-js 等字符串时返回 true。
 */
static bool detect_frida() {
    int fd = open("/proc/self/maps", O_RDONLY);
    if (fd < 0) return false;

    char buf[4096];
    ssize_t n = read(fd, buf, sizeof(buf) - 1);
    close(fd);

    if (n <= 0) return false;
    buf[n] = '\0';

    // Frida 特征字符串
    const char* signatures[] = {
        "frida", "gadget", "gum-js", "linjector",
        "frida-agent", "frida-server", "frida-gadget",
        nullptr
    };

    for (int i = 0; signatures[i] != nullptr; i++) {
        if (strstr(buf, signatures[i]) != nullptr) {
            return true;
        }
    }

    return false;
}

// ==================== 后台监控线程 ====================

static volatile bool g_monitor_running = false;
static pthread_t g_monitor_thread = 0;

/**
 * 后台监控线程体。
 * 每隔 5-15 秒（随机间隔）检查 TracerPid 和 Frida 特征。
 * 检测到调试 → kill(getpid(), SIGKILL) 立即崩溃。
 */
static void* monitor_thread_fn(void* /* arg */) {
    // 随机种子（使用 tid 作为熵源，避免引入时间函数）
    unsigned int seed = static_cast<unsigned int>(gettid());
    int check_count = 0;

    while (g_monitor_running) {
        // 随机间隔 5-15 秒（使用简单 LCG 避免引入 rand() 库依赖）
        seed = seed * 1103515245 + 12345;
        int sleep_sec = 5 + (seed % 11);  // 5 + [0, 10] = [5, 15]
        sleep(sleep_sec);

        if (!g_monitor_running) break;

        // 检查 1：TracerPid
        int tracerPid = read_tracer_pid();
        if (tracerPid > 0 && tracerPid != 0) {
            // 被调试中 → 静默崩溃（不输出日志，避免被 hook 的 log 函数捕获）
            kill(getpid(), SIGKILL);
            // 如果 kill 失败（被 hook），使用 _exit 绕过 atexit 清理
            _exit(1);
        }

        check_count++;

        // 检查 2：Frida（每 3 次 TracerPid 检查执行一次，减少性能开销）
        if (check_count % 3 == 0) {
            if (detect_frida()) {
                kill(getpid(), SIGKILL);
                _exit(1);
            }
        }
    }

    return nullptr;
}

// ==================== JNI 导出 ====================

extern "C" {

/**
 * 启动反调试监控。
 * 仅在 BuildConfig.DEBUG == false 时由 Kotlin 层调用。
 *
 * 返回：
 *   jboolean：JNI_TRUE = 启动成功，JNI_FALSE = 已在运行
 */
JNIEXPORT jboolean JNICALL
Java_com_ai_stargglechat_native_AntiDebug_startMonitoring(
    JNIEnv* /* env */, jclass /* clazz */
) {
    if (g_monitor_running) {
        return JNI_FALSE;  // 已在运行
    }

    // 初始检查：启动线程前先快速扫一遍
    int tracerPid = read_tracer_pid();
    if (tracerPid > 0 && tracerPid != 0) {
        kill(getpid(), SIGKILL);
        _exit(1);
    }

    if (detect_frida()) {
        kill(getpid(), SIGKILL);
        _exit(1);
    }

    g_monitor_running = true;
    int rc = pthread_create(&g_monitor_thread, nullptr, monitor_thread_fn, nullptr);
    if (rc != 0) {
        g_monitor_running = false;
        return JNI_FALSE;
    }

    // 将线程与主线程分离（后台运行，不需要 join）
    pthread_detach(g_monitor_thread);
    return JNI_TRUE;
}

/**
 * 停止反调试监控。
 */
JNIEXPORT void JNICALL
Java_com_ai_stargglechat_native_AntiDebug_stopMonitoring(
    JNIEnv* /* env */, jclass /* clazz */
) {
    g_monitor_running = false;
}

/**
 * 执行一次主动检测（非后台轮询）。
 * 返回 true 表示检测到调试器/Frida。
 */
JNIEXPORT jboolean JNICALL
Java_com_ai_stargglechat_native_AntiDebug_detectDebugger(
    JNIEnv* /* env */, jclass /* clazz */
) {
    int tracerPid = read_tracer_pid();
    if (tracerPid > 0 && tracerPid != 0) {
        return JNI_TRUE;
    }
    return detect_frida() ? JNI_TRUE : JNI_FALSE;
}

} // extern "C"
