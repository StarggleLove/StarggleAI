// com/ai/stargglechat/StarggleChatApp.kt
package com.ai.stargglechat

import android.app.Activity
import android.app.Application
import android.content.Context
import android.os.Bundle
import android.util.Log
import androidx.core.view.WindowCompat
import android.content.pm.ApplicationInfo
import com.ai.stargglechat.config.AppLocaleConfig
import com.ai.stargglechat.config.AppLogger
import com.ai.stargglechat.config.SwitchConfig
import com.ai.stargglechat.data.local.AppDatabase
import com.ai.stargglechat.data.local.VectorBackfillStoreImpl
// SecureKeyMigration 已废弃：company_info 表已移除
import com.ai.stargglechat.data.local.encryption.SecureStorage
import com.ai.stargglechat.data.local.identity.IdentityStore
import com.ai.stargglechat.data.local.identity.SharedPreferencesIdentityStore
import com.ai.stargglechat.data.repository.UserInfoRepository
import com.ai.stargglechat.data.service.CleanupService
import com.ai.stargglechat.data.service.GuestIdentityService
import com.ai.stargglechat.embedding.EmbeddingBackfill
import com.ai.stargglechat.embedding.EmbeddingService
import com.ai.stargglechat.native.AntiDebug
import com.ai.stargglechat.native.IntegrityCheck
import com.ai.stargglechat.native.EnvironmentCheck
import com.ai.stargglechat.network.NetworkMonitor
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Application 类：初始化数据库、依赖注入等
 * 在所有服务模块迁移完成后，编写此类进行整体测试。
 */
class StarggleChatApp : Application() {

    /**
     * 数据库实例，全局共享
     */
    lateinit var database: AppDatabase
        private set

    /** 本地身份 / 云会话状态（prefs 收口）。 */
    lateinit var identityStore: IdentityStore
        private set

    lateinit var guestIdentityService: GuestIdentityService
        private set

    private val applicationScope = CoroutineScope(SupervisorJob())

    override fun onCreate() {
        super.onCreate()
        instance = this

        // 初始化日志开关（debug 构建才输出完整请求报文等大体积日志）
        AppLogger.init(this)

        // 同步写入本地身份：必须早于 MainActivity，保证 getSavedUserId() 永不为空。
        // 云会话是否有效不影响本地身份；访客模式下 userId = localUserId。
        val prefsIdentityStore = SharedPreferencesIdentityStore(
            getSharedPreferences(IdentityStore.PREFS_NAME, Context.MODE_PRIVATE)
        )
        identityStore = IdentityStore(prefsIdentityStore)
        val identity = identityStore.ensureLocalIdentity()

        // 功能开关：必须早于 MainActivity（AIItemViewModel init 会在首帧读取 online 开关）；
        // 与身份共用同一 prefs 文件（同名 prefs 返回同一实例），key 不同互不干扰
        SwitchConfig.init(prefsIdentityStore)

        // 应用语言偏好：必须早于 MainActivity.attachBaseContext（attach 时按此包裹 locale）；
        // 与身份/开关共用同一 prefs 文件，key 不同互不干扰
        AppLocaleConfig.init(prefsIdentityStore)

        // 网络状态监听：离线横幅与云端请求快速失败共用
        NetworkMonitor.init(this)

        // Phase 1 安全加固：初始化加密存储（必须在任何 DB 访问之前）
        SecureStorage.init(this)

        // Phase 2 安全加固：启动反调试防护（仅 Release 构建）
        // 使用运行时 FLAG_DEBUGGABLE 而非 BuildConfig.DEBUG（避免编译期常量被 patch）
        val isDebug = (applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0
        if (!isDebug) {
            AntiDebug.start()
        }

        // Phase 3 安全加固：完整性校验 + 环境检测
        if (!isDebug) {
            // 异步执行完整性校验（文件 IO ~50ms，不阻塞启动）
            applicationScope.launch(Dispatchers.IO) {
                try {
                    val status = IntegrityCheck.getStatus()
                    if (!status.isClean) {
                        Log.w("StarggleChatApp", "完整性校验未通过: $status")
                    }

                    val env = EnvironmentCheck.evaluate()
                    if (env.shouldDegrade) {
                        Log.w("StarggleChatApp",
                            "环境风险等级: ${env.riskLevel.label} " +
                            "(模拟器=${env.isEmulator}, Root=${env.isRooted}, " +
                            "EMU分数=${env.emulatorScore}, ROOT分数=${env.rootScore})")
                    }
                } catch (e: Exception) {
                    Log.e("StarggleChatApp", "Phase 3 安全检查异常", e)
                }
            }
        }

        // 初始化 Room 数据库
        database = AppDatabase.getInstance(this)

        // 访客身份：确保 localUserId 对应的 user_info 行存在（幂等，异步不阻塞启动）
        guestIdentityService = GuestIdentityService(UserInfoRepository(database.userInfoDao()))
        applicationScope.launch(Dispatchers.IO) {
            try {
                guestIdentityService.ensureGuestUser(identity.localUserId)
            } catch (e: Exception) {
                Log.e("StarggleChatApp", "初始化访客身份失败", e)
            }
        }

        // RAG 向量引擎预热 + 一次性向量重建：
        // assets 拷贝（165MB）+ 模型加载耗时较长，提前后台执行；失败静默降级（无 RAG）
        applicationScope.launch(Dispatchers.IO) {
            val embeddingService = EmbeddingService.getInstance(this@StarggleChatApp)
            embeddingService.warmUp()
            // 引擎就绪后（上限 90s）检查向量模型版本标记，必要时重建全部语义向量；
            // 未就绪则本轮放弃，下次启动重试（重建本身幂等）
            val deadline = System.currentTimeMillis() + 90_000L
            while (!embeddingService.isAvailable() && System.currentTimeMillis() < deadline) {
                delay(500)
            }
            if (!embeddingService.isAvailable()) return@launch
            try {
                EmbeddingBackfill(
                    VectorBackfillStoreImpl(database),
                    embeddingService,
                    database.appMetaDao()
                ).runIfNeeded()
            } catch (e: Exception) {
                Log.e("StarggleChatApp", "语义向量重建失败（下次启动重试）", e)
            }
        }

        // Phase 1 安全加固：迁移现有明文 API Key 到加密存储（后台执行）
        // 🔴 必须在 database 初始化之后执行，否则会 UninitializedPropertyAccessException
        // SecureKeyMigration 已废弃：company_info 表已移除，运营商由云服务端管理

        val dbFile = database.openHelper.readableDatabase.path
        Log.d("DB", "数据库路径: $dbFile")

        // 修复 UCrop 在 Android 15+ 边缘到边缘（edge-to-edge）模式下
        // 工具栏 × 和 ✓ 按钮被状态栏遮挡的问题
        registerActivityLifecycleCallbacks(object : ActivityLifecycleCallbacks {
            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {
                if (activity.javaClass.name == "com.yalantis.ucrop.UCropActivity") {
                    WindowCompat.setDecorFitsSystemWindows(activity.window, true)
                }
            }
            override fun onActivityStarted(activity: Activity) {}
            override fun onActivityResumed(activity: Activity) {}
            override fun onActivityPaused(activity: Activity) {}
            override fun onActivityStopped(activity: Activity) {}
            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) {}
            override fun onActivityDestroyed(activity: Activity) {}
        })

        // 启动时清理冗余数据
        CleanupService.runOnStartup(database.openHelper.writableDatabase, applicationScope)

        // TODO: 初始化其他全局依赖（如 Repository、网络客户端等）
        // 例如：
        // val aiModelRepo = AiModelInfoRepository(database.aiModelInfoDao())
        // ...
    }

    companion object {
        /**
         * Application 全局实例，方便在其他地方获取 Context 或数据库
         */
        lateinit var instance: StarggleChatApp
            private set

        /**
         * 获取数据库实例
         */
        fun getDatabase(): AppDatabase = instance.database
    }
}