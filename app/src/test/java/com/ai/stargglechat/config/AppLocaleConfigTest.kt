package com.ai.stargglechat.config

import com.ai.stargglechat.data.local.identity.IdentityKeyValueStore
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test

/**
 * AppLocaleConfig 语言偏好语义：
 * - 默认 system（跟随系统），未 init 时读取也必须返回 system（fail-safe）。
 * - 持久化了非法值/脏值 → 归一回 system（或合法值的小写去空格形式）。
 * - setLanguage 写内存 + 持久化；resetForTest 回到未初始化默认态。
 */
class AppLocaleConfigTest {

    /** 内存 fake store，记录写入值供持久化断言。 */
    private class FakeStore : IdentityKeyValueStore {
        val strings = mutableMapOf<String, String>()
        val booleans = mutableMapOf<String, Boolean>()
        override fun getString(key: String): String? = strings[key]
        override fun putString(key: String, value: String) { strings[key] = value }
        override fun remove(key: String) { strings.remove(key); booleans.remove(key) }
        override fun getBoolean(key: String, default: Boolean): Boolean = booleans[key] ?: default
        override fun putBoolean(key: String, value: Boolean) { booleans[key] = value }
    }

    @Before
    fun setUp() {
        AppLocaleConfig.resetForTest()
    }

    @After
    fun tearDown() {
        // 进程级单例：防止语言偏好泄漏给同 JVM 的其它测试类
        AppLocaleConfig.resetForTest()
    }

    @Test
    fun `defaults to system before init`() {
        assertEquals(AppLocaleConfig.LANG_SYSTEM, AppLocaleConfig.currentTag)
    }

    @Test
    fun `reads persisted zh after init`() {
        val store = FakeStore().apply { putString(AppLocaleConfig.KEY_LANGUAGE, AppLocaleConfig.LANG_ZH) }
        AppLocaleConfig.init(store)
        assertEquals(AppLocaleConfig.LANG_ZH, AppLocaleConfig.currentTag)
    }

    @Test
    fun `reads persisted en after init`() {
        val store = FakeStore().apply { putString(AppLocaleConfig.KEY_LANGUAGE, AppLocaleConfig.LANG_EN) }
        AppLocaleConfig.init(store)
        assertEquals(AppLocaleConfig.LANG_EN, AppLocaleConfig.currentTag)
    }

    @Test
    fun `persisted unknown value falls back to system`() {
        val store = FakeStore().apply { putString(AppLocaleConfig.KEY_LANGUAGE, "fr") }
        AppLocaleConfig.init(store)
        assertEquals(AppLocaleConfig.LANG_SYSTEM, AppLocaleConfig.currentTag)
    }

    @Test
    fun `persisted null value falls back to system`() {
        AppLocaleConfig.init(FakeStore())
        assertEquals(AppLocaleConfig.LANG_SYSTEM, AppLocaleConfig.currentTag)
    }

    @Test
    fun `setLanguage updates memory and persists`() {
        val store = FakeStore()
        AppLocaleConfig.init(store)
        AppLocaleConfig.setLanguage(AppLocaleConfig.LANG_EN)
        assertEquals(AppLocaleConfig.LANG_EN, AppLocaleConfig.currentTag)
        assertEquals(AppLocaleConfig.LANG_EN, store.strings[AppLocaleConfig.KEY_LANGUAGE])

        AppLocaleConfig.setLanguage(AppLocaleConfig.LANG_ZH)
        assertEquals(AppLocaleConfig.LANG_ZH, store.strings[AppLocaleConfig.KEY_LANGUAGE])

        AppLocaleConfig.setLanguage(AppLocaleConfig.LANG_SYSTEM)
        assertEquals(AppLocaleConfig.LANG_SYSTEM, store.strings[AppLocaleConfig.KEY_LANGUAGE])
    }

    @Test
    fun `dirty input is normalized`() {
        assertEquals(AppLocaleConfig.LANG_EN, AppLocaleConfig.normalizeTag(" EN "))
        assertEquals(AppLocaleConfig.LANG_ZH, AppLocaleConfig.normalizeTag("ZH"))
        assertEquals(AppLocaleConfig.LANG_SYSTEM, AppLocaleConfig.normalizeTag(null))
        assertEquals(AppLocaleConfig.LANG_SYSTEM, AppLocaleConfig.normalizeTag(""))
        assertEquals(AppLocaleConfig.LANG_SYSTEM, AppLocaleConfig.normalizeTag("fr"))
        assertEquals(AppLocaleConfig.LANG_SYSTEM, AppLocaleConfig.normalizeTag("zh-CN"))
    }

    @Test
    fun `setLanguage without init stays in memory only`() {
        AppLocaleConfig.setLanguage(AppLocaleConfig.LANG_EN)
        assertEquals(AppLocaleConfig.LANG_EN, AppLocaleConfig.currentTag)

        // 重新 init 一个空 store：未持久化过，应回落默认 system
        AppLocaleConfig.resetForTest()
        AppLocaleConfig.init(FakeStore())
        assertEquals(AppLocaleConfig.LANG_SYSTEM, AppLocaleConfig.currentTag)
    }

    @Test
    fun `resetForTest returns to uninitialized system state`() {
        AppLocaleConfig.init(FakeStore())
        AppLocaleConfig.setLanguage(AppLocaleConfig.LANG_EN)
        AppLocaleConfig.resetForTest()
        assertEquals(AppLocaleConfig.LANG_SYSTEM, AppLocaleConfig.currentTag)
    }
}
