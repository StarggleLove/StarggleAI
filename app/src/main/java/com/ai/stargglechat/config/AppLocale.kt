package com.ai.stargglechat.config

import android.content.Context
import android.content.res.Configuration
import android.os.LocaleList
import com.ai.stargglechat.StarggleChatApp
import java.util.Locale

/**
 * 应用内语言取串与 locale 包裹助手。
 *
 * 分层约定（试点迁移确立）：
 * - Compose 组合期文本：一律 stringResource(R.string.x)——LocalContext 已是
 *   attachBaseContext 包过 locale 的 Activity context，跟随语言切换；
 * - 命令式文本（ViewModel 的 toast、Activity 的 Toast、非组合回调）：一律
 *   [string]——不能依赖 Application resources（Application 的 attachBaseContext
 *   一进程只跑一次，切换后会话内会过期），也不能依赖 Activity context（VM 无引用）。
 *
 * 语言归一：本项目只支持中英两种资源（values/=中文默认，values-en/=英文），
 * 任何 zh* 变体归一为中文，其余语种一律英文。
 */
object AppLocale {

    /** 纯函数，JVM 可测：任意 Locale → "zh"/"en"。zh*（含 zh_CN/zh_TW/zh_HK/zh_Hans）→ 中文，其余 → 英文。 */
    fun resolveTagFromLocale(locale: Locale?): String {
        val language = locale?.language?.lowercase(Locale.ROOT)
        return if (language != null && language.startsWith(AppLocaleConfig.LANG_ZH)) {
            AppLocaleConfig.LANG_ZH
        } else {
            AppLocaleConfig.LANG_EN
        }
    }

    /** 当前实际生效的语言 tag：手动指定优先，system 模式按系统首个语言归一。 */
    fun resolveCurrentTag(): String {
        return when (val tag = AppLocaleConfig.currentTag) {
            AppLocaleConfig.LANG_ZH, AppLocaleConfig.LANG_EN -> tag
            else -> resolveTagFromLocale(systemLocale())
        }
    }

    /** 当前生效 Locale（中文简体/英文，二者均 LTR）。 */
    fun currentLocale(): Locale {
        return when (resolveCurrentTag()) {
            AppLocaleConfig.LANG_ZH -> Locale.SIMPLIFIED_CHINESE
            else -> Locale.ENGLISH
        }
    }

    /**
     * MainActivity.attachBaseContext 用：把 base 包裹为当前语言的 context。
     * 缓存 key 同时包含偏好 tag 与系统语言表——覆盖「手动切换」与「system 模式下 OS 语言变化」两类失效。
     */
    fun wrapContext(base: Context): Context {
        val config = Configuration(base.resources.configuration)
        config.setLocale(currentLocale())
        return base.createConfigurationContext(config)
    }

    /**
     * VM / 命令式 Toast 取串：AppLocale.string(R.string.item_login_success)，
     * 带插值：AppLocale.string(R.string.item_batch_delete_success, count)。
     */
    fun string(resId: Int, vararg formatArgs: Any?): String =
        localizedContext().getString(resId, *formatArgs)

    // ── 内部：localizedContext 缓存（key 变化才重建 createConfigurationContext） ──

    /** 单一 volatile 不可变 holder：key 与 context 原子配对，避免读者看到「新 key + 旧 context」。 */
    private data class Cache(val key: String, val context: Context)

    @Volatile
    private var cache: Cache? = null

    private val lock = Any()

    private fun localizedContext(): Context {
        val key = cacheKey()
        cache?.takeIf { it.key == key }?.let { return it.context }
        synchronized(lock) {
            cache?.takeIf { it.key == key }?.let { return it.context }
            val app = StarggleChatApp.instance
            val config = Configuration(app.resources.configuration)
            config.setLocale(currentLocale())
            val context = app.createConfigurationContext(config)
            cache = Cache(key, context)
            return context
        }
    }

    private fun cacheKey(): String =
        "${AppLocaleConfig.currentTag}|${LocaleList.getDefault().toLanguageTags()}"

    private fun systemLocale(): Locale? {
        return try {
            LocaleList.getDefault().get(0)
        } catch (_: Exception) {
            Locale.getDefault()
        }
    }
}
