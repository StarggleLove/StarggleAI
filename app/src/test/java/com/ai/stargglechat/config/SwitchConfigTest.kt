package com.ai.stargglechat.config

import com.ai.stargglechat.data.local.identity.IdentityKeyValueStore
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * SwitchConfig 开关语义：
 * - 默认关（单机直连），未 init 时读取也必须返回 false（fail-closed）。
 * - setOnlineMode 写内存 + 持久化；init 后从持久层恢复。
 * - resetForTest 回到未初始化的默认关状态。
 */
class SwitchConfigTest {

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
        SwitchConfig.resetForTest()
    }

    @After
    fun tearDown() {
        // SwitchConfig 是进程级单例：防止 isOnlineMode=true 泄漏给同 JVM 的其它测试类
        SwitchConfig.resetForTest()
    }

    @Test
    fun `defaults to offline before init`() {
        assertFalse(SwitchConfig.isOnlineMode)
    }

    @Test
    fun `reads persisted value after init`() {
        val store = FakeStore().apply {
            putBoolean(SwitchConfig.KEY_ONLINE_MODE, true)
        }
        SwitchConfig.init(store)
        assertTrue(SwitchConfig.isOnlineMode)
    }

    @Test
    fun `setOnlineMode updates memory and persists`() {
        val store = FakeStore()
        SwitchConfig.init(store)
        SwitchConfig.setOnlineMode(true)
        assertTrue(SwitchConfig.isOnlineMode)
        assertTrue(store.booleans[SwitchConfig.KEY_ONLINE_MODE] == true)

        SwitchConfig.setOnlineMode(false)
        assertFalse(SwitchConfig.isOnlineMode)
        assertFalse(store.booleans[SwitchConfig.KEY_ONLINE_MODE] == true)
    }

    @Test
    fun `setOnlineMode without init stays in memory only and defaults persist as false`() {
        SwitchConfig.setOnlineMode(true)
        assertTrue(SwitchConfig.isOnlineMode)

        // 重新 init 一个空 store：未持久化过，应回落默认关
        SwitchConfig.resetForTest()
        SwitchConfig.init(FakeStore())
        assertFalse(SwitchConfig.isOnlineMode)
    }

    @Test
    fun `resetForTest returns to uninitialized offline state`() {
        SwitchConfig.init(FakeStore())
        SwitchConfig.setOnlineMode(true)
        SwitchConfig.resetForTest()
        assertFalse(SwitchConfig.isOnlineMode)
    }
}
