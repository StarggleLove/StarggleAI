# StarggleChat Native Security Module
# Phase 2 — 核心资产 Native 下沉 + 反调试
cmake_minimum_required(VERSION 3.22.1)
project("starggle_jni")

# C++17 标准（结构化绑定、constexpr if、string_view）
set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

# Release 构建优化
set(CMAKE_CXX_FLAGS_RELEASE "${CMAKE_CXX_FLAGS_RELEASE} -Os -fvisibility=hidden -fdata-sections -ffunction-sections -fno-exceptions -fno-rtti")
set(CMAKE_SHARED_LINKER_FLAGS_RELEASE "${CMAKE_SHARED_LINKER_FLAGS_RELEASE} -Wl,--gc-sections -Wl,--strip-all")

# ------------------------------
# 源文件
# ------------------------------
add_library(starggle_jni SHARED
    jni_bridge.cpp
    prompt_protection.cpp
    foreshadowing_native.cpp
    anti_debug.cpp
    integrity_check.cpp
    environment_check.cpp
)

# ------------------------------
# 链接系统库
# ------------------------------
target_link_libraries(starggle_jni
    android    # JNI + AAssetManager
    log        # __android_log_print
)
