# ============================================================
# StarggleChat ProGuard/R8 混淆规则
# ============================================================

# ---- 调试信息（release 保留行号，方便排查 crash）----
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile
-keepattributes *Annotation*
-keepattributes Signature
-keepattributes Exceptions

# ---- 保留 Serializable ----
-keepclassmembers class * implements java.io.Serializable {
    static final long serialVersionUID;
    private static final java.io.ObjectStreamField[] serialPersistentFields;
    !static !transient <fields>;
    private void writeObject(java.io.ObjectOutputStream);
    private void readObject(java.io.ObjectInputStream);
    java.lang.Object writeReplace();
    java.lang.Object readResolve();
}

# ---- 保留 Parcelable ----
-keepclassmembers class * implements android.os.Parcelable {
    public static final android.os.Parcelable$Creator CREATOR;
}

# ---- 保留枚举 ----
-keepclassmembers enum * {
    public static **[] values();
    public static ** valueOf(java.lang.String);
}

# ============================================================
# Room 数据库
# ============================================================
-keep class com.ai.stargglechat.data.local.AppDatabase { *; }
-keep class com.ai.stargglechat.data.local.AppDatabase$Companion { *; }

# 保留所有 Entity（Room 依赖反射读字段）
-keep class com.ai.stargglechat.data.local.entity.** { *; }
-keep class com.ai.stargglechat.data.local.entity.adventure.** { *; }

# 保留所有 DAO（Room 在编译期生成实现类，但接口签名不能混淆）
-keep interface com.ai.stargglechat.data.local.dao.** { *; }
-keep interface com.ai.stargglechat.data.local.dao.adventure.** { *; }

# 保留 Room 生成的实现类
-keep class com.ai.stargglechat.data.local.AppDatabase_Impl { *; }
-keep class **_Impl { *; }

# Room 编译期生成的文件（Entity 的字段名不能混淆）
-keepclassmembers class com.ai.stargglechat.data.local.entity.** {
    <fields>;
    *** *(...);
}
-keepclassmembers class com.ai.stargglechat.data.local.entity.adventure.** {
    <fields>;
    *** *(...);
}

# Room Migration（内部类）
-keep class com.ai.stargglechat.data.local.AppDatabase$Migration_* { *; }

# ============================================================
# Gson 序列化
# ============================================================
# 保留所有使用 @SerializedName 的 model
-keep class com.ai.stargglechat.data.model.** { *; }
-keepclassmembers class com.ai.stargglechat.data.model.** {
    <fields>;
    *** *(...);
}

# Gson 泛型类型（TypeToken）
-keep class com.google.gson.** { *; }
-keep class com.google.gson.reflect.TypeToken { *; }
-keepclassmembers,allowobfuscation class * {
    @com.google.gson.annotations.SerializedName <fields>;
}
-keepclassmembers class * {
    @com.google.gson.annotations.Expose <fields>;
}
-dontwarn com.google.gson.**

# ============================================================
# Retrofit + OkHttp
# ============================================================
-keep class com.ai.stargglechat.network.ApiService { *; }
-keep class com.ai.stargglechat.network.RetrofitClient { *; }
-keep class com.ai.stargglechat.network.RetrofitClient$Companion { *; }

# Retrofit 接口方法签名
-keepclassmembers interface com.ai.stargglechat.network.** {
    public *;
}

# Retrofit 自身
-dontwarn retrofit2.**
-keep class retrofit2.** { *; }
-keepattributes RuntimeVisibleAnnotations, RuntimeVisibleParameterAnnotations
-keepattributes RuntimeInvisibleAnnotations, RuntimeInvisibleParameterAnnotations
-keepclassmembers,allowshrinking,allowobfuscation interface * {
    @retrofit2.http.* <methods>;
}

# OkHttp
-dontwarn okhttp3.**
-dontwarn okio.**
-keep class okhttp3.** { *; }
-keep class okio.** { *; }

# OkHttp SSE
-keep class okhttp3.sse.** { *; }

# ============================================================
# Coil 图片加载
# ============================================================
-dontwarn coil.**
-keep class coil.** { *; }

# ============================================================
# LiteRT-LM（Google AI Edge，EmbeddingGemma-2 .litertlm 推理）
# ============================================================
# 保留所有 native 方法
-keepclasseswithmembernames class * {
    native <methods>;
}
-keep class com.google.ai.edge.litertlm.** { *; }
-keepclasseswithmembernames class com.google.ai.edge.litertlm.** {
    native <methods>;
}
-dontwarn com.google.ai.edge.litertlm.**

# ============================================================
# Kotlin
# ============================================================
# Kotlin 协程
-keepnames class kotlinx.coroutines.internal.MainDispatcherFactory {}
-keepnames class kotlinx.coroutines.CoroutineExceptionHandler {}
-keepclassmembers class kotlinx.coroutines.** {
    volatile <fields>;
}
-dontwarn kotlinx.coroutines.**

# Kotlin 反射 / 序列化
-keep class kotlin.Metadata { *; }
-keep class kotlin.reflect.** { *; }

# kotlinx.serialization（如果后续加入）
-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.AnnotationsKt
-keepclassmembers class kotlinx.serialization.json.** {
    *** Companion;
}
-keepclasseswithmembers class kotlinx.serialization.json.** {
    kotlinx.serialization.KSerializer serializer(...);
}

# data class 的 copy/componentN 保留（Compose 状态重组可能需要）
-keepclassmembers class com.ai.stargglechat.data.model.** {
    *** copy(...);
    *** component*();
}

# ============================================================
# Jetpack Compose
# ============================================================
# Compose 运行时
-dontwarn androidx.compose.**
-keep class androidx.compose.** { *; }

# Navigation Compose
-keep class androidx.navigation.** { *; }

# ============================================================
# AndroidX / Jetpack
# ============================================================
# DataStore
-keep class androidx.datastore.** { *; }
-dontwarn androidx.datastore.**

# Lifecycle / ViewModel
-keep class * extends androidx.lifecycle.ViewModel { *; }
-keep class * extends androidx.lifecycle.AndroidViewModel { *; }

# WebView JavaScript Interface（如果用到）
-keepclassmembers class * {
    @android.webkit.JavascriptInterface <methods>;
}

# ============================================================
# 第三方工具
# ============================================================
# ucrop 图片裁剪
-dontwarn com.yalantis.ucrop.**
-keep class com.yalantis.ucrop.** { *; }

# ============================================================
# Phase 1 + Phase 2 安全加固
# ============================================================
# 加密存储（EncryptedSharedPreferences）
-keep class com.ai.stargglechat.data.local.encryption.** { *; }

# Native 桥接类（Phase 2 + Phase 3: JNI 入口必须保留完整签名）
-keep class com.ai.stargglechat.native.PromptProtection {
    public *** get*(...);
    private static java.lang.String get*Native(...);
}
-keep class com.ai.stargglechat.native.AntiDebug {
    public *** start(...);
    public *** checkNow(...);
    private static native *** startMonitoring(...);
    private static native *** stopMonitoring();
    private static native *** detectDebugger();
}
-keep class com.ai.stargglechat.native.ForeshadowingNative {
    public static native *** calculatePressure(...);
    public static native *** isExpired(...);
    public static native *** getPressureTier(...);
    public static *** isAvailable;
}
-keep class com.ai.stargglechat.native.IntegrityCheck {
    public *** verifySignature(...);
    public *** verifyDexIntegrity(...);
    public *** isCompromised(...);
    public *** getStatus(...);
    private static native *** verifySignatureNative(...);
    private static native *** verifyDexNative(...);
    private static native *** getIntegrityFlags(...);
}
-keep class com.ai.stargglechat.native.EnvironmentCheck {
    public *** evaluate(...);
    public *** reevaluate(...);
    private static native *** getRiskFlags(...);
    private static native *** isEmulator(...);
    private static native *** isRooted(...);
    private static native *** getEmulatorScore(...);
    private static native *** getRootScore(...);
    private static native *** getRiskLevel(...);
    private static native *** rescan(...);
}

# 所有 native 方法签名不可混淆
-keepclasseswithmembernames class * {
    native <methods>;
}

# Security-Crypto 库
-dontwarn androidx.security.crypto.**
-keep class androidx.security.crypto.** { *; }

# Phase 2 激进混淆策略
# ============================================================
# 重打包 + 类名扁平化（repackageclasses 已包含 flattenpackagehierarchy 效果）
-repackageclasses com.ai.stargglechat.internal
-allowaccessmodification
-overloadaggressively

# 资源字符串混淆
-mergeinterfacesaggressively

# Release 模式下删除所有 Log 调用（阻止 logcat 泄露）
-assumenosideeffects class android.util.Log {
    public static *** d(...);
    public static *** v(...);
    public static *** i(...);
    public static *** w(...);
    public static *** e(...);
}
-assumenosideeffects class com.ai.stargglechat.config.AppLogger {
    public *** d(...);
    public *** e(...);
    public *** w(...);
    public *** i(...);
    public *** v(...);
}

# 删除所有 SourceFile 和行号信息（增加崩溃分析难度，权衡后可注释）
# -dontkeep SourceFile,LineNumberTable

# ============================================================
# 自定义 View / Application（保留构造和入口）
# ============================================================
-keep class com.ai.stargglechat.MainActivity { *; }
-keep class com.ai.stargglechat.StarggleChatApp { *; }
-keep class com.ai.stargglechat.ui.** { *; }

# 自定义 View（保持构造函数不被混淆）
-keepclasseswithmembers class * {
    public <init>(android.content.Context, android.util.AttributeSet);
}
-keepclasseswithmembers class * {
    public <init>(android.content.Context, android.util.AttributeSet, int);
}

# R8 资源缩减：保留关键资源
-keepclassmembers class com.ai.stargglechat.R$* {
    public static <fields>;
}
