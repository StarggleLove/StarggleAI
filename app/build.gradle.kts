import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.ksp)
}

android {
    namespace = "com.ai.stargglechat"
    compileSdk = 36

    // JVM 单元测试：android.jar 桩方法返回默认值而非抛 "not mocked" RuntimeException。
    // AppLogger 等依赖 android.util.Log 的代码可在本地单测中直接调用。
    testOptions {
        unitTests.isReturnDefaultValues = true
    }

    defaultConfig {
        applicationId = "com.ai.stargglechat"
        minSdk = 24
        targetSdk = 36
        versionCode = 1
        versionName = "1.0"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    // Phase 2 安全加固：CMake 原生构建配置
    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.22.1"
        }
    }

    buildFeatures {
        compose = true
    }

    ndkVersion = "27.0.12077973"

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            // Phase 2：Release 禁用 JNI 调试 + 去除符号表
            isJniDebuggable = false
            // Phase 2 安全加固：NDK ABI 过滤（仅打包主流架构，减少 .so 体积）——打包永远全量
            // 注：litertlm 原生库仅提供 arm64-v8a / x86_64，无 armeabi-v7a（32 位设备不再支持）
            ndk {
                abiFilters += listOf("arm64-v8a", "x86_64")
                debugSymbolLevel = "none"
            }
        }
        debug {
            // 开发提速：debug 不跑 R8（全程序分析无增量，改一行也要全量过一遍），混淆只在 release 验证
            isMinifyEnabled = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            isDebuggable = true
            // 开发期只编一个 ABI：gradle.properties 配 devAbi=x86_64（模拟器）或 arm64-v8a（真机）；
            // 不配则 debug 也全量编译两 ABI。release 不受此开关影响，永远全量。
            val devAbi = project.findProperty("devAbi")?.toString()?.trim()
            ndk {
                abiFilters += if (devAbi.isNullOrBlank()) {
                    listOf("arm64-v8a", "x86_64")
                } else {
                    listOf(devAbi)
                }
            }
        }
    }

    applicationVariants.all {
        val variant = this
        variant.outputs.all {
            val output = this as com.android.build.gradle.internal.api.BaseVariantOutputImpl
            output.outputFileName = "starggle.apk"
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
        isCoreLibraryDesugaringEnabled = true
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
}

dependencies {
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.appcompat)
    implementation(libs.androidx.swiperefreshlayout)
    implementation(libs.androidx.webkit)
    implementation("androidx.activity:activity-ktx:1.11.0")
    implementation("com.google.android.material:material:1.10.0")

    // === 单元测试 ===
    testImplementation(libs.junit)
    testImplementation("io.mockk:mockk:1.13.12")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.9.0")
    testImplementation("app.cash.turbine:turbine:1.1.0")
    testImplementation("org.json:json:20240303")  // JVM 测试用，替代 stub android.jar 中的 org.json

    // === 设备测试 ===
    androidTestImplementation(libs.androidx.junit)
    androidTestImplementation(libs.androidx.espresso.core)
    androidTestImplementation("androidx.room:room-testing:2.7.1")
    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation(libs.androidx.compose.ui.test.junit4)
    debugImplementation(libs.androidx.compose.ui.tooling)
    debugImplementation(libs.androidx.compose.ui.test.manifest)

    // === 网络请求 ===
    implementation("com.squareup.retrofit2:retrofit:2.11.0")
    implementation("com.squareup.retrofit2:converter-gson:2.11.0")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("com.squareup.okhttp3:logging-interceptor:4.12.0")
    implementation("com.squareup.okhttp3:okhttp-sse:4.12.0")

    // === 图片 / UI ===
    implementation("io.coil-kt:coil-compose:2.6.0")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.0")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
    implementation("androidx.navigation:navigation-compose:2.7.7")
    implementation("androidx.datastore:datastore-preferences:1.1.0")

    // === 安全加密存储（Phase 1：API Key 加密） ===
    implementation("androidx.security:security-crypto:1.1.0")
    implementation("androidx.compose.material:material-icons-extended:1.6.7")
    implementation("com.github.yalantis:ucrop:2.2.8")

    // === Room 数据库 ===
    implementation(libs.room.runtime)
    implementation(libs.room.ktx)
    ksp(libs.room.compiler)

    coreLibraryDesugaring("com.android.tools:desugar_jdk_libs_nio:2.0.4")

    // === LiteRT-LM 推理引擎（EmbeddingGemma-2 .litertlm 模型；自带 tokenizer，替代旧 litert + 纯 Kotlin SentencePieceTokenizer）===
    implementation(libs.litertlm)

    // ✅ 已移除：com.google.ai.edge.litert:litert / litert-support（随旧 .tflite 路径一并退役）
    // ✅ 已移除：ai.djl.sentencepiece:sentencepiece（仅含 Linux x86_64 JNI，不支持 Android ARM）
}