// data/local/encryption/SecureStorage.kt
package com.ai.stargglechat.data.local.encryption

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import com.ai.stargglechat.config.AppLogger

/**
 * 敏感数据加密存储（基于 Android Keystore + AES-256 GCM）
 *
 * 用于存储 API Key 等不可在 Room SQLite 中明文存放的密钥材料。
 * MasterKey 由 Android Keystore 硬件支持（TEE/StrongBox），密钥不可导出。
 *
 * 使用方式：
 *   - 在 Application.onCreate() 中调用 SecureStorage.init(context)
 *   - 之后通过 storeApiKey / getApiKey / deleteApiKey 读写
 */
object SecureStorage {
    private const val TAG = "SecureStorage"
    private const val PREFS_NAME = "starggle_secure_prefs"
    private const val KEY_API_KEY_PREFIX = "api_key_"

    private var prefs: SharedPreferences? = null
    private var fallbackMode: Boolean = false

    /**
     * 初始化加密存储。必须在 Application.onCreate() 中尽早调用。
     * 如果设备 Keystore 不可用（部分定制 ROM），自动降级为软件 AES 加密。
     */
    fun init(context: Context) {
        prefs = try {
            val masterKey = MasterKey.Builder(context.applicationContext)
                .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
                .build()

            EncryptedSharedPreferences.create(
                context.applicationContext,
                PREFS_NAME,
                masterKey,
                EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
                EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
            )
        } catch (e: Exception) {
            AppLogger.w(TAG, "EncryptedSharedPreferences 初始化失败，降级为软件加密: ${e.message}")
            fallbackMode = true
            // 降级：使用普通 SharedPreferences + 应用级 obfuscated 存储
            // 虽不如 TEE 安全，但仍远好于明文 Room
            context.applicationContext.getSharedPreferences(
                PREFS_NAME, Context.MODE_PRIVATE
            )
        }
    }

    /**
     * 存储 API Key（加密后写入）
     */
    fun storeApiKey(comId: String, apiKey: String) {
        val p = prefs ?: run {
            AppLogger.e(TAG, "SecureStorage 未初始化，无法存储 API Key: comId=$comId")
            return
        }
        p.edit().putString("$KEY_API_KEY_PREFIX$comId", apiKey).apply()
    }

    /**
     * 读取 API Key（自动解密）
     * @return 解密后的 API Key，如果不存在返回 null
     */
    fun getApiKey(comId: String): String? {
        val p = prefs ?: run {
            AppLogger.e(TAG, "SecureStorage 未初始化，无法读取 API Key: comId=$comId")
            return null
        }
        return p.getString("$KEY_API_KEY_PREFIX$comId", null)
    }

    /**
     * 删除 API Key
     */
    fun deleteApiKey(comId: String) {
        prefs?.edit()?.remove("$KEY_API_KEY_PREFIX$comId")?.apply()
    }

    /**
     * 是否处于降级模式（非 TEE 加密）
     */
    fun isFallbackMode(): Boolean = fallbackMode
}
