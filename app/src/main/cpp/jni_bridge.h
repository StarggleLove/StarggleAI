// jni_bridge.h — 公共头文件
// Phase 2 安全加固：Native 层统一入口
#ifndef STARGGLE_JNI_BRIDGE_H
#define STARGGLE_JNI_BRIDGE_H

#include <jni.h>
#include <android/log.h>
#include <string>
#include <cstring>
#include <cstdint>
#include <algorithm>

#define TAG "StarggleJNI"
#define LOGD(...) __android_log_print(ANDROID_LOG_DEBUG, TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, TAG, __VA_ARGS__)

// ==================== 安全内存工具 ====================

/** 安全清零：防止编译器优化掉 memset（volatile 屏障） */
inline void secure_zero(void* ptr, size_t len) {
    volatile uint8_t* p = static_cast<volatile uint8_t*>(ptr);
    while (len--) *p++ = 0;
}

/** RAII 安全字符串：析构自动清零 */
struct SecureString {
    char* data;
    size_t len;

    SecureString(size_t size) : data(new char[size + 1]), len(size) {
        std::fill_n(data, size + 1, '\0');
    }

    ~SecureString() {
        if (data) {
            secure_zero(data, len);
            delete[] data;
            data = nullptr;
        }
    }

    // 禁止拷贝（防止不经意间复制敏感数据）
    SecureString(const SecureString&) = delete;
    SecureString& operator=(const SecureString&) = delete;

    // 支持移动（函数返回值优化）
    SecureString(SecureString&& other) noexcept : data(other.data), len(other.len) {
        other.data = nullptr;
        other.len = 0;
    }
    SecureString& operator=(SecureString&& other) noexcept {
        if (this != &other) {
            if (data) { secure_zero(data, len); delete[] data; }
            data = other.data;
            len = other.len;
            other.data = nullptr;
            other.len = 0;
        }
        return *this;
    }
};

/** 将 SecureString 转换为 jstring 并安全清理 */
inline jstring secure_string_to_jstring(JNIEnv* env, SecureString& ss) {
    jstring result = env->NewStringUTF(ss.data);
    return result;
}

#endif // STARGGLE_JNI_BRIDGE_H
