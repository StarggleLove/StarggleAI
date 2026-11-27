// integrity_check.cpp
// Phase 3 安全加固：APK 签名校验 + classes.dex 完整性保护
//
// 1. APK 签名校验：纯 Native 调用 PackageManager 获取签名证书 SHA-256，
//    比对硬编码值。不匹配 → 静默降级（不崩溃，返回"服务异常"）。
// 2. classes.dex 校验：解析 APK（ZIP 格式），提取 classes.dex 并 SHA-256，
//    比对编译期注入的期望值。不匹配 → 同上降级。
//
// 防 hook 措施：
//   - 不依赖 Kotlin/Java 层传入 Context（全部通过 ActivityThread JNI 获取）
//   - SHA-256 内联实现（不调用 MessageDigest，避免 Java 层 hook）
//   - 固定时间比对（constant-time comparison）

#include "jni_bridge.h"
#include <string>
#include <fcntl.h>
#include <unistd.h>
#include <sys/stat.h>

// ==================== 硬编码完整性基准 ====================

// Release 签名证书 SHA-256（64 字符大写十六进制）
// 获取方式：
//   keytool -list -v -keystore <your-release.keystore> -alias <alias> | grep SHA256
// 或 Gradle：
//   ./gradlew signingReport
//
// 哨兵值 000...000 表示未配置 —— 此时校验始终通过（不阻塞开发流程）。
// TODO: Release 前替换为实际证书 SHA-256
static const char* EXPECTED_SIGNATURE_SHA256 =
    "0000000000000000000000000000000000000000000000000000000000000000";

// classes.dex 期望 SHA-256（64 字符大写十六进制）
// 哨兵值全零表示未配置 —— 跳过 DEX 校验。
// 生成方式：
//   sha256sum app/build/intermediates/dex/release/mergeDexRelease/classes.dex
// TODO: Release 前替换为实际 classes.dex SHA-256
static const char* EXPECTED_DEX_SHA256 =
    "0000000000000000000000000000000000000000000000000000000000000000";

// ==================== SHA-256 内联实现 ====================
// 不依赖 libcrypto / MessageDigest，避免被 Java 层 hook。

namespace sha256 {

    static const uint32_t K[64] = {
        0x428a2f98, 0x71374491, 0xb5c0fbcf, 0xe9b5dba5,
        0x3956c25b, 0x59f111f1, 0x923f82a4, 0xab1c5ed5,
        0xd807aa98, 0x12835b01, 0x243185be, 0x550c7dc3,
        0x72be5d74, 0x80deb1fe, 0x9bdc06a7, 0xc19bf174,
        0xe49b69c1, 0xefbe4786, 0x0fc19dc6, 0x240ca1cc,
        0x2de92c6f, 0x4a7484aa, 0x5cb0a9dc, 0x76f988da,
        0x983e5152, 0xa831c66d, 0xb00327c8, 0xbf597fc7,
        0xc6e00bf3, 0xd5a79147, 0x06ca6351, 0x14292967,
        0x27b70a85, 0x2e1b2138, 0x4d2c6dfc, 0x53380d13,
        0x650a7354, 0x766a0abb, 0x81c2c92e, 0x92722c85,
        0xa2bfe8a1, 0xa81a664b, 0xc24b8b70, 0xc76c51a3,
        0xd192e819, 0xd6990624, 0xf40e3585, 0x106aa070,
        0x19a4c116, 0x1e376c08, 0x2748774c, 0x34b0bcb5,
        0x391c0cb3, 0x4ed8aa4a, 0x5b9cca4f, 0x682e6ff3,
        0x748f82ee, 0x78a5636f, 0x84c87814, 0x8cc70208,
        0x90befffa, 0xa4506ceb, 0xbef9a3f7, 0xc67178f2
    };

    static inline uint32_t rotr(uint32_t x, uint32_t n) {
        return (x >> n) | (x << (32 - n));
    }

    struct Context {
        uint8_t  buf[64];
        uint32_t state[8];
        uint64_t count;
    };

    static void init(Context* ctx) {
        ctx->state[0] = 0x6a09e667; ctx->state[1] = 0xbb67ae85;
        ctx->state[2] = 0x3c6ef372; ctx->state[3] = 0xa54ff53a;
        ctx->state[4] = 0x510e527f; ctx->state[5] = 0x9b05688c;
        ctx->state[6] = 0x1f83d9ab; ctx->state[7] = 0x5be0cd19;
        ctx->count = 0;
    }

    static void transform(uint32_t state[8], const uint8_t block[64]) {
        uint32_t w[64];
        for (int i = 0; i < 16; i++) {
            w[i] = ((uint32_t)block[i*4] << 24) | ((uint32_t)block[i*4+1] << 16)
                 | ((uint32_t)block[i*4+2] << 8)  |  (uint32_t)block[i*4+3];
        }
        for (int i = 16; i < 64; i++) {
            uint32_t s0 = rotr(w[i-15], 7) ^ rotr(w[i-15], 18) ^ (w[i-15] >> 3);
            uint32_t s1 = rotr(w[i-2], 17) ^ rotr(w[i-2], 19) ^ (w[i-2] >> 10);
            w[i] = w[i-16] + s0 + w[i-7] + s1;
        }
        uint32_t a=state[0], b=state[1], c=state[2], d=state[3];
        uint32_t e=state[4], f=state[5], g=state[6], h=state[7];
        for (int i = 0; i < 64; i++) {
            uint32_t S1 = rotr(e,6) ^ rotr(e,11) ^ rotr(e,25);
            uint32_t ch = (e & f) ^ (~e & g);
            uint32_t t1 = h + S1 + ch + K[i] + w[i];
            uint32_t S0 = rotr(a,2) ^ rotr(a,13) ^ rotr(a,22);
            uint32_t maj = (a & b) ^ (a & c) ^ (b & c);
            uint32_t t2 = S0 + maj;
            h=g; g=f; f=e; e=d+t1; d=c; c=b; b=a; a=t1+t2;
        }
        state[0]+=a; state[1]+=b; state[2]+=c; state[3]+=d;
        state[4]+=e; state[5]+=f; state[6]+=g; state[7]+=h;
    }

    void update(Context* ctx, const uint8_t* data, size_t len) {
        size_t i = (size_t)(ctx->count & 63);
        ctx->count += len;
        for (size_t n = 0; n < len; n++) {
            ctx->buf[i++] = data[n];
            if (i == 64) { transform(ctx->state, ctx->buf); i = 0; }
        }
    }

    void finalize(Context* ctx, uint8_t digest[32]) {
        size_t i = (size_t)(ctx->count & 63);
        ctx->buf[i++] = 0x80;
        if (i > 56) {
            while (i < 64) ctx->buf[i++] = 0;
            transform(ctx->state, ctx->buf);
            i = 0;
        }
        while (i < 56) ctx->buf[i++] = 0;
        uint64_t bits = ctx->count * 8;
        ctx->buf[56] = (uint8_t)(bits >> 56); ctx->buf[57] = (uint8_t)(bits >> 48);
        ctx->buf[58] = (uint8_t)(bits >> 40); ctx->buf[59] = (uint8_t)(bits >> 32);
        ctx->buf[60] = (uint8_t)(bits >> 24); ctx->buf[61] = (uint8_t)(bits >> 16);
        ctx->buf[62] = (uint8_t)(bits >> 8);  ctx->buf[63] = (uint8_t)(bits);
        transform(ctx->state, ctx->buf);
        for (int j = 0; j < 8; j++) {
            digest[j*4]   = (uint8_t)(ctx->state[j] >> 24);
            digest[j*4+1] = (uint8_t)(ctx->state[j] >> 16);
            digest[j*4+2] = (uint8_t)(ctx->state[j] >> 8);
            digest[j*4+3] = (uint8_t)(ctx->state[j]);
        }
    }

    __attribute__((noinline))
    void hash(const uint8_t* data, size_t len, uint8_t digest[32]) {
        Context ctx;
        init(&ctx);
        update(&ctx, data, len);
        finalize(&ctx, digest);
    }

} // namespace sha256

// ==================== 十六进制工具 ====================

/** 32 字节 → 64 字符大写十六进制字符串 */
static void bytes_to_hex(const uint8_t* bytes, char hex[65]) {
    static const char TABLE[] = "0123456789ABCDEF";
    for (int i = 0; i < 32; i++) {
        hex[i * 2]     = TABLE[bytes[i] >> 4];
        hex[i * 2 + 1] = TABLE[bytes[i] & 0x0F];
    }
    hex[64] = '\0';
}

/** 固定时间字符串比对（防时序侧信道） */
__attribute__((noinline))
static bool constant_time_strcmp(const char* a, const char* b, int len) {
    int diff = 0;
    for (int i = 0; i < len; i++) {
        diff |= (unsigned char)a[i] ^ (unsigned char)b[i];
    }
    return diff == 0;
}

/** 检查 SHA-256 基准是否已配置（非哨兵全零值） */
static bool is_configured(const char* expected_hex) {
    for (int i = 0; i < 64; i++) {
        if (expected_hex[i] != '0') return true;
    }
    return false;
}

// ==================== JNI 获取 Application Context ====================

/**
 * 纯 Native 获取 Application Context。
 * 通过 android.app.ActivityThread 静态方法获取，不依赖 Kotlin 传入。
 */
static jobject get_application_context(JNIEnv* env) {
    jclass activityThreadClass = env->FindClass("android/app/ActivityThread");
    if (activityThreadClass == nullptr) {
        env->ExceptionClear();
        return nullptr;
    }

    jmethodID currentAT = env->GetStaticMethodID(
        activityThreadClass, "currentActivityThread",
        "()Landroid/app/ActivityThread;");
    if (currentAT == nullptr) {
        env->ExceptionClear();
        return nullptr;
    }

    jobject activityThread = env->CallStaticObjectMethod(activityThreadClass, currentAT);
    if (activityThread == nullptr) return nullptr;

    jmethodID getApp = env->GetMethodID(
        activityThreadClass, "getApplication",
        "()Landroid/app/Application;");
    if (getApp == nullptr) {
        env->ExceptionClear();
        return nullptr;
    }

    return env->CallObjectMethod(activityThread, getApp);
}

// ==================== APK 签名校验 ====================

/**
 * 通过 JNI ActivityThread → Application → PackageManager → PackageInfo
 * 获取 APK 签名证书 SHA-256 并与硬编码值比对。
 *
 * 兼容 API 28+ SigningInfo 和旧 API GET_SIGNATURES。
 */
__attribute__((noinline))
static bool verify_apk_signature(JNIEnv* env) {
    jobject context = get_application_context(env);
    if (context == nullptr) return false;

    jclass contextClass = env->FindClass("android/content/Context");
    jmethodID getPkgManager = env->GetMethodID(
        contextClass, "getPackageManager",
        "()Landroid/content/pm/PackageManager;");
    jmethodID getPkgName = env->GetMethodID(
        contextClass, "getPackageName", "()Ljava/lang/String;");

    jobject pkgManager = env->CallObjectMethod(context, getPkgManager);
    jstring pkgName = (jstring)env->CallObjectMethod(context, getPkgName);
    if (pkgManager == nullptr || pkgName == nullptr) return false;

    jclass pkgManagerClass = env->FindClass("android/content/pm/PackageManager");

    // 先尝试 API 28+ GET_SIGNING_CERTIFICATES (0x08000000)
    const jint GET_SIGNING_CERTIFICATES = 0x08000000;
    jmethodID getPkgInfoNew = env->GetMethodID(
        pkgManagerClass, "getPackageInfo",
        "(Ljava/lang/String;I)Landroid/content/pm/PackageInfo;");

    jbyteArray certBytes = nullptr;

    jobject pkgInfo = env->CallObjectMethod(
        pkgManager, getPkgInfoNew, pkgName, GET_SIGNING_CERTIFICATES);
    env->DeleteLocalRef(pkgName);

    if (pkgInfo != nullptr && !env->ExceptionCheck()) {
        // API 28+：使用 SigningInfo.getApkContentsSigners()
        jclass pkgInfoClass = env->FindClass("android/content/pm/PackageInfo");
        jfieldID signingInfoField = env->GetFieldID(
            pkgInfoClass, "signingInfo", "Landroid/content/pm/SigningInfo;");
        jobject signingInfo = env->GetObjectField(pkgInfo, signingInfoField);

        if (signingInfo != nullptr) {
            jclass signingInfoClass = env->FindClass("android/content/pm/SigningInfo");
            jmethodID getApkContentsSigners = env->GetMethodID(
                signingInfoClass, "getApkContentsSigners",
                "()[Landroid/content/pm/Signature;");
            jobjectArray signers = (jobjectArray)env->CallObjectMethod(
                signingInfo, getApkContentsSigners);

            if (signers != nullptr) {
                jobject signature = env->GetObjectArrayElement(signers, 0);
                if (signature != nullptr) {
                    jclass sigClass = env->FindClass("android/content/pm/Signature");
                    jmethodID toByteArray = env->GetMethodID(
                        sigClass, "toByteArray", "()[B");
                    certBytes = (jbyteArray)env->CallObjectMethod(signature, toByteArray);
                }
            }
        }
    } else {
        env->ExceptionClear();
        // 回退到旧 API：GET_SIGNATURES (0x40)
        jmethodID getPkgInfoOld = env->GetMethodID(
            pkgManagerClass, "getPackageInfo",
            "(Ljava/lang/String;I)Landroid/content/pm/PackageInfo;");
        jstring pkgName2 = (jstring)env->CallObjectMethod(context, getPkgName);
        jobject pkgInfoOld = env->CallObjectMethod(
            pkgManager, getPkgInfoOld, pkgName2, 0x40);
        env->DeleteLocalRef(pkgName2);

        if (pkgInfoOld != nullptr) {
            jclass pkgInfoClass = env->FindClass("android/content/pm/PackageInfo");
            jfieldID sigsField = env->GetFieldID(
                pkgInfoClass, "signatures", "[Landroid/content/pm/Signature;");
            jobjectArray sigs = (jobjectArray)env->GetObjectField(
                pkgInfoOld, sigsField);

            if (sigs != nullptr) {
                jobject signature = env->GetObjectArrayElement(sigs, 0);
                if (signature != nullptr) {
                    jclass sigClass = env->FindClass("android/content/pm/Signature");
                    jmethodID toByteArray = env->GetMethodID(
                        sigClass, "toByteArray", "()[B");
                    certBytes = (jbyteArray)env->CallObjectMethod(signature, toByteArray);
                }
            }
        }
    }

    if (certBytes == nullptr) return false;

    jsize certLen = env->GetArrayLength(certBytes);
    jbyte* certData = env->GetByteArrayElements(certBytes, nullptr);

    uint8_t digest[32];
    sha256::hash(reinterpret_cast<const uint8_t*>(certData), (size_t)certLen, digest);
    env->ReleaseByteArrayElements(certBytes, certData, JNI_ABORT);

    char hex[65];
    bytes_to_hex(digest, hex);
    return constant_time_strcmp(hex, EXPECTED_SIGNATURE_SHA256, 64);
}

// ==================== classes.dex 完整性校验 ====================

// Minimal ZIP parser constants
static const uint32_t ZIP_LOCAL_FILE_SIG  = 0x04034b50;
static const uint32_t ZIP_EOCD_SIG        = 0x06054b50;

static inline uint32_t read_le32(const uint8_t* p) {
    return (uint32_t)p[0] | ((uint32_t)p[1] << 8)
         | ((uint32_t)p[2] << 16) | ((uint32_t)p[3] << 24);
}

/**
 * 通过 JNI 获取 APK 路径（context.getPackageCodePath()），
 * 解析 ZIP 找到 classes.dex，计算 SHA-256 并比对。
 *
 * classes.dex 在 APK 中以 STORE（不压缩）方式存储，
 * 因此可以直接哈希原始字节。
 */
__attribute__((noinline))
static bool verify_dex_integrity(JNIEnv* env) {
    jobject context = get_application_context(env);
    if (context == nullptr) return false;

    // 获取 APK 路径
    jclass contextClass = env->FindClass("android/content/Context");
    jmethodID getPackageCodePath = env->GetMethodID(
        contextClass, "getPackageCodePath", "()Ljava/lang/String;");
    jstring apkPathJ = (jstring)env->CallObjectMethod(context, getPackageCodePath);
    if (apkPathJ == nullptr) return false;

    const char* apkPath = env->GetStringUTFChars(apkPathJ, nullptr);
    if (apkPath == nullptr) return false;

    // 打开 APK 文件
    int fd = open(apkPath, O_RDONLY);
    env->ReleaseStringUTFChars(apkPathJ, apkPath);

    if (fd < 0) return false;

    // 获取文件大小
    struct stat st;
    if (fstat(fd, &st) != 0) { close(fd); return false; }
    off_t fsize = st.st_size;
    if (fsize < 22) { close(fd); return false; }  // 最小 ZIP 文件 22 字节

    // 读取 EOCD 尾部（最多 65535 + 22 字节）
    uint8_t eocd_buf[1024];
    off_t eocd_start = (fsize > 1024) ? (fsize - 1024) : 0;
    ssize_t eocd_len_actual = fsize - eocd_start;
    if (eocd_len_actual > (ssize_t)sizeof(eocd_buf)) eocd_len_actual = sizeof(eocd_buf);
    lseek(fd, eocd_start, SEEK_SET);
    if (read(fd, eocd_buf, (size_t)eocd_len_actual) != eocd_len_actual) {
        close(fd); return false;
    }

    // 搜索 EOCD 签名
    int eocd_offset = -1;
    for (int i = (int)eocd_len_actual - 22; i >= 0; i--) {
        if (read_le32(eocd_buf + i) == ZIP_EOCD_SIG) {
            eocd_offset = i;
            break;
        }
    }
    if (eocd_offset < 0) { close(fd); return false; }

    // 从 EOCD 读取中央目录信息
    uint32_t cd_size   = read_le32(eocd_buf + eocd_offset + 12);
    uint32_t cd_offset = read_le32(eocd_buf + eocd_offset + 16);

    // 读取中央目录
    uint8_t* cd_buf = new uint8_t[cd_size];
    lseek(fd, cd_offset, SEEK_SET);
    if (read(fd, cd_buf, cd_size) != (ssize_t)cd_size) {
        delete[] cd_buf; close(fd); return false;
    }

    // 遍历中央目录，查找 "classes.dex"
    uint32_t local_header_offset = 0;
    uint32_t compressed_size = 0;
    uint32_t pos = 0;
    bool found = false;

    while (pos < cd_size) {
        if (read_le32(cd_buf + pos) != 0x02014b50) break;  // 中央目录条目签名
        uint16_t name_len         = cd_buf[pos + 28] | ((uint16_t)cd_buf[pos + 29] << 8);
        uint16_t extra_len        = cd_buf[pos + 30] | ((uint16_t)cd_buf[pos + 31] << 8);
        uint16_t comment_len      = cd_buf[pos + 32] | ((uint16_t)cd_buf[pos + 33] << 8);
        uint32_t local_offset     = read_le32(cd_buf + pos + 42);
        uint32_t csize            = read_le32(cd_buf + pos + 20);

        const char* name = reinterpret_cast<const char*>(cd_buf + pos + 46);

        if (name_len == 12) {
            // "classes.dex" 恰好 12 字符
            bool match = true;
            const char* target = "classes.dex";
            for (int j = 0; j < 12; j++) {
                if (name[j] != target[j]) { match = false; break; }
            }
            if (match) {
                local_header_offset = local_offset;
                compressed_size = csize;
                found = true;
                break;
            }
        }

        pos += 46 + name_len + extra_len + comment_len;
    }
    delete[] cd_buf;

    // 验证 ZIP 结构一致性
    if (!found || compressed_size == 0) { close(fd); return false; }

    // 读取并跳过本地文件头（30 + filename + extra），定位到文件数据
    lseek(fd, local_header_offset, SEEK_SET);
    uint8_t local_hdr[30];
    if (read(fd, local_hdr, 30) != 30) { close(fd); return false; }
    if (read_le32(local_hdr) != ZIP_LOCAL_FILE_SIG) { close(fd); return false; }

    uint16_t fname_len = local_hdr[26] | ((uint16_t)local_hdr[27] << 8);
    uint16_t fextra_len = local_hdr[28] | ((uint16_t)local_hdr[29] << 8);
    lseek(fd, fname_len + fextra_len, SEEK_CUR);  // 跳至数据段

    // 逐块哈希 classes.dex 内容
    sha256::Context sha_ctx;
    sha256::init(&sha_ctx);
    uint8_t buf[8192];
    uint32_t remaining = compressed_size;
    while (remaining > 0) {
        size_t to_read = (remaining > sizeof(buf)) ? sizeof(buf) : remaining;
        ssize_t n = read(fd, buf, to_read);
        if (n <= 0) { close(fd); return false; }
        sha256::update(&sha_ctx, buf, (size_t)n);
        remaining -= (uint32_t)n;
    }
    close(fd);

    uint8_t digest[32];
    sha256::finalize(&sha_ctx, digest);

    char hex[65];
    bytes_to_hex(digest, hex);
    return constant_time_strcmp(hex, EXPECTED_DEX_SHA256, 64);
}

// ==================== JNI 导出 ====================

extern "C" {

/**
 * 验证 APK 签名完整性。
 * 返回 JNI_TRUE 表示签名匹配预期值。
 */
JNIEXPORT jboolean JNICALL
Java_com_ai_stargglechat_native_IntegrityCheck_verifySignatureNative(
    JNIEnv* env, jclass /* clazz */) {
    // 哨兵处理：未配置期望值时跳过校验
    if (!is_configured(EXPECTED_SIGNATURE_SHA256)) return JNI_TRUE;
    return verify_apk_signature(env) ? JNI_TRUE : JNI_FALSE;
}

/**
 * 验证 classes.dex 完整性。
 * 返回 JNI_TRUE 表示 classes.dex 哈希匹配预期值。
 */
JNIEXPORT jboolean JNICALL
Java_com_ai_stargglechat_native_IntegrityCheck_verifyDexNative(
    JNIEnv* env, jclass /* clazz */) {
    if (!is_configured(EXPECTED_DEX_SHA256)) return JNI_TRUE;
    return verify_dex_integrity(env) ? JNI_TRUE : JNI_FALSE;
}

/**
 * 获取完整性状态位掩码。
 *   bit 0 (0x01): APK 签名匹配
 *   bit 1 (0x02): classes.dex 匹配
 *   bit 2 (0x04): 预留 — .so 段校验
 *
 * 返回值 0x07 = 全部通过，0x00 = 全部失败（高度可疑）。
 */
JNIEXPORT jint JNICALL
Java_com_ai_stargglechat_native_IntegrityCheck_getIntegrityFlags(
    JNIEnv* env, jclass /* clazz */) {
    jint flags = 0;

    if (!is_configured(EXPECTED_SIGNATURE_SHA256) || verify_apk_signature(env)) {
        flags |= 0x01;
    }
    if (!is_configured(EXPECTED_DEX_SHA256) || verify_dex_integrity(env)) {
        flags |= 0x02;
    }

    return flags;
}

} // extern "C"
