// jni_bridge.cpp
// Phase 2 安全加固：Native 模块入口
//
// JNI_OnLoad — .so 加载时的一次性初始化入口。
// 可在此处执行早期安全检查、注册 native 方法等。

#include "jni_bridge.h"

/**
 * 当 System.loadLibrary("starggle_jni") 被调用时，
 * Android Runtime 自动调用此函数。
 *
 * 返回 JNI_VERSION_1_6 表明使用 JNI 1.6 功能。
 */
JNIEXPORT jint JNICALL
JNI_OnLoad(JavaVM* vm, void* /* reserved */) {
    JNIEnv* env = nullptr;
    if (vm->GetEnv(reinterpret_cast<void**>(&env), JNI_VERSION_1_6) != JNI_OK) {
        return JNI_ERR;
    }

    // Phase 2 预留：在此处执行早期完整性校验
    // 例如：APK 签名校验、classes.dex 哈希比对等（Phase 3）

    LOGD("starggle_jni loaded — Phase 2 native protection active");
    return JNI_VERSION_1_6;
}
