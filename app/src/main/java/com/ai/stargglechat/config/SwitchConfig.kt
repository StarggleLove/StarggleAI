package com.ai.stargglechat.config

import com.ai.stargglechat.data.local.identity.IdentityKeyValueStore

/**
 * 全局功能开关（进程级单例，Application.onCreate 初始化一次）。
 *
 * - [isOnlineMode] = false（默认，单机模式）：LLM 直连用户自配的运营商/模型，
 *   登录可选，行为与纯单机版完全一致。
 * - [isOnlineMode] = true（联网模式）：LLM 出站统一走 StarggleAPI 网关
 *   （见 [com.ai.stargglechat.network.llm.StarggleGateway]），启动时强制登录。
 *
 * 线程安全：写方只有主线程（Application.onCreate / 未来的设置 UI），读方是 IO
 * 工作线程；boolean 单写无 read-modify-write，@Volatile 足够。setOnlineMode
 * 先改内存后落盘——切换瞬间新请求即用新值，属可接受语义。
 */
object SwitchConfig {

    const val KEY_ONLINE_MODE = "switch_online_mode"

    /** 硬要求：默认关（单机直连）。 */
    private const val DEFAULT_ONLINE_MODE = false

    @Volatile
    private var store: IdentityKeyValueStore? = null

    @Volatile
    private var onlineMode: Boolean = DEFAULT_ONLINE_MODE

    /** Application.onCreate 调用一次；未 init 时读值为默认关（fail-closed）。 */
    fun init(store: IdentityKeyValueStore) {
        this.store = store
        this.onlineMode = store.getBoolean(KEY_ONLINE_MODE, DEFAULT_ONLINE_MODE)
    }

    val isOnlineMode: Boolean
        get() = onlineMode

    /** 显式设置并持久化；未 init 时仅改内存（供单测）。 */
    fun setOnlineMode(enabled: Boolean) {
        onlineMode = enabled
        store?.putBoolean(KEY_ONLINE_MODE, enabled)
    }

    /** 仅单测用：回到未初始化的默认关状态。 */
    fun resetForTest() {
        store = null
        onlineMode = DEFAULT_ONLINE_MODE
    }
}
