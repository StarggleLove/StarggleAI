package com.ai.stargglechat.network

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import com.ai.stargglechat.config.AppLogger
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class NetworkStatus {
    UNKNOWN,
    ONLINE,
    OFFLINE
}

/**
 * 全局网络状态监听。
 *
 * UNKNOWN 阶段不拦截任何请求（避免启动瞬间误判离线），
 * 只有明确拿到"无网络/未验证"才进入 OFFLINE。
 */
object NetworkMonitor {
    private const val TAG = "NetworkMonitor"

    private val _status = MutableStateFlow(NetworkStatus.UNKNOWN)
    val status: StateFlow<NetworkStatus> = _status.asStateFlow()

    @Volatile
    private var initialized = false
    private var connectivityManager: ConnectivityManager? = null

    fun init(context: Context) {
        if (initialized) return
        initialized = true
        val cm = context.applicationContext
            .getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        if (cm == null) {
            AppLogger.w(TAG, "ConnectivityManager 不可用，跳过网络监听")
            return
        }
        connectivityManager = cm
        try {
            // 先注册回调再读取初值：冷启动瞬间拿不到 activeNetwork 时保持 UNKNOWN，
            // 由回调决定 ONLINE/OFFLINE，避免误判离线拦截登录/同步。
            cm.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) = refreshFromCallback()
                override fun onLost(network: Network) = refreshFromCallback()
                override fun onCapabilitiesChanged(
                    network: Network,
                    networkCapabilities: NetworkCapabilities
                ) = refreshFromCallback()
            })
            _status.value = readStatus(cm, allowUnknown = true)
        } catch (e: Exception) {
            AppLogger.w(TAG, "注册网络监听失败: ${e.message}")
        }
    }

    fun isOffline(): Boolean = _status.value == NetworkStatus.OFFLINE

    /**
     * 纯函数，便于 JVM 单测。
     * 只有"没有 INTERNET 能力"才判定离线；有网络但未被系统校验（常见于门户网络）
     * 返回 UNKNOWN，允许请求自行尝试并快速失败，避免把可用网络误判为离线。
     */
    fun classify(hasInternet: Boolean, validated: Boolean): NetworkStatus = when {
        !hasInternet -> NetworkStatus.OFFLINE
        validated -> NetworkStatus.ONLINE
        else -> NetworkStatus.UNKNOWN
    }

    private fun refreshFromCallback() {
        connectivityManager?.let { _status.value = readStatus(it, allowUnknown = false) }
    }

    private fun readStatus(cm: ConnectivityManager, allowUnknown: Boolean): NetworkStatus {
        val active = cm.activeNetwork
        if (active == null) {
            return if (allowUnknown) NetworkStatus.UNKNOWN else NetworkStatus.OFFLINE
        }
        val caps = cm.getNetworkCapabilities(active)
        if (caps == null) {
            return if (allowUnknown) NetworkStatus.UNKNOWN else NetworkStatus.OFFLINE
        }
        return classify(
            hasInternet = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET),
            validated = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
        )
    }
}

object NetworkGuard {
    const val OFFLINE_MESSAGE = "当前网络不可用，云端功能暂时无法使用"

    /** 返回 false 表示应快速失败，调用方直接提示并返回。 */
    fun ensureOnline(): Boolean = !NetworkMonitor.isOffline()
}
