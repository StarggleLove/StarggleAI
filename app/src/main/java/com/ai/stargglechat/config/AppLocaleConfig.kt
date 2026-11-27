package com.ai.stargglechat.config

import com.ai.stargglechat.data.local.identity.IdentityKeyValueStore

/**
 * 应用语言偏好（进程级单例，Application.onCreate 初始化一次）。
 *
 * - [LANG_SYSTEM]（默认）：跟随系统语言，由 [AppLocale] 按系统 LocaleList 归一为 zh/en；
 * - [LANG_ZH] / [LANG_EN]：用户在个人中心手动指定，覆盖系统语言。
 *
 * 与 [SwitchConfig] 同款模式：@Volatile 内存值 + IdentityKeyValueStore 落盘，
 * 共用 "app_prefs" 文件（同名 prefs 返回同一实例），key 不同互不干扰。
 * 线程安全：写方只有主线程（设置 UI），读方可能来自 IO 工作线程（ViewModel 取串）；
 * String 单写无 read-modify-write，@Volatile 足够。
 */
object AppLocaleConfig {

    const val KEY_LANGUAGE = "app_language"

    const val LANG_SYSTEM = "system"
    const val LANG_ZH = "zh"
    const val LANG_EN = "en"

    /** 三个合法取值（语言切换弹窗的选项顺序）。 */
    val supportedTags = listOf(LANG_SYSTEM, LANG_ZH, LANG_EN)

    @Volatile
    private var store: IdentityKeyValueStore? = null

    @Volatile
    private var languageTag: String = LANG_SYSTEM

    /** Application.onCreate 调用一次；脏值/未知值回落 system（fail-safe）。 */
    fun init(store: IdentityKeyValueStore) {
        this.store = store
        this.languageTag = normalizeTag(store.getString(KEY_LANGUAGE))
    }

    /** 当前持久化的语言偏好（恒 ∈ supportedTags，注意 system 不代表实际生效语言）。 */
    val currentTag: String
        get() = languageTag

    /** 显式设置并持久化；非法值归一为 system。未 init 时仅改内存（供单测）。 */
    fun setLanguage(rawTag: String) {
        val tag = normalizeTag(rawTag)
        languageTag = tag
        store?.putString(KEY_LANGUAGE, tag)
    }

    /** 归一：null/空白/不在支持集合 → system。JVM 可测的纯逻辑。 */
    fun normalizeTag(raw: String?): String {
        val t = raw?.trim()?.lowercase()
        return if (t in supportedTags) t!! else LANG_SYSTEM
    }

    /** 仅单测用：回到未初始化的默认 system 状态。 */
    fun resetForTest() {
        store = null
        languageTag = LANG_SYSTEM
    }
}
