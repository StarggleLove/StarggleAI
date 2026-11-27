package com.ai.stargglechat.data.local.identity

import android.content.SharedPreferences
import java.util.UUID

/**
 * 本地身份与云会话分离：
 * - localUserId 一次生成、永不变，保证登出/令牌失效后本地数据仍可访问；
 * - userId 永远等于"当前本地身份"，兼容既有所有按 user_id 查询的 DAO；
 * - isLoggedIn/authToken 只代表云端会话，可选。
 */
enum class IdentityKind {
    GUEST,
    CLOUD
}

data class LocalIdentity(
    val activeUserId: String,
    val localUserId: String,
    val kind: IdentityKind,
    val isCloudSession: Boolean
)

/** 抽象 prefs 读写，便于 JVM 单测替换。 */
interface IdentityKeyValueStore {
    fun getString(key: String): String?
    fun putString(key: String, value: String)
    fun remove(key: String)
    fun getBoolean(key: String, default: Boolean): Boolean
    fun putBoolean(key: String, value: Boolean)
}

/** SharedPreferences 适配器。 */
class SharedPreferencesIdentityStore(
    private val prefs: SharedPreferences
) : IdentityKeyValueStore {
    override fun getString(key: String): String? = prefs.getString(key, null)
    override fun putString(key: String, value: String) {
        prefs.edit().putString(key, value).apply()
    }

    override fun remove(key: String) {
        prefs.edit().remove(key).apply()
    }

    override fun getBoolean(key: String, default: Boolean): Boolean =
        prefs.getBoolean(key, default)

    override fun putBoolean(key: String, value: Boolean) {
        prefs.edit().putBoolean(key, value).apply()
    }
}

class IdentityStore(private val store: IdentityKeyValueStore) {

    companion object {
        const val PREFS_NAME = "app_prefs"
        const val KEY_LOCAL_USER_ID = "localUserId"
        const val KEY_IDENTITY_KIND = "identityKind"
        const val KEY_USER_ID = "userId"
        const val KEY_IS_LOGGED_IN = "isLoggedIn"
        const val KEY_LOGIN_ID = "loginId"
        const val KEY_AUTH_TOKEN = "authToken"

        const val KIND_GUEST = "guest"
        const val KIND_CLOUD = "cloud"
        const val LOCAL_ID_PREFIX = "local_"

        /** 生成不依赖 Snowflake 的本地 id：local_ + 32 位十六进制。 */
        fun newLocalUserId(): String =
            LOCAL_ID_PREFIX + UUID.randomUUID().toString().replace("-", "")
    }

    /**
     * 幂等确保本地身份存在。兼容旧版本已登录用户：
     * 保留旧 userId 作为当前身份，同时生成备用 localUserId。
     */
    fun ensureLocalIdentity(): LocalIdentity {
        val localUserId = ensureLocalUserIdInternal()

        val savedUserId = store.getString(KEY_USER_ID)
        val cloudLoggedIn = store.getBoolean(KEY_IS_LOGGED_IN, false)
        val savedKind = store.getString(KEY_IDENTITY_KIND)

        // 只有"已登录 + 有真实账号 id"才算云身份；否则一律回落本地身份。
        val effectiveKind = if (cloudLoggedIn && !savedUserId.isNullOrBlank() && savedKind != KIND_GUEST) {
            IdentityKind.CLOUD
        } else {
            IdentityKind.GUEST
        }

        val activeUserId = if (effectiveKind == IdentityKind.CLOUD) {
            savedUserId!!
        } else {
            if (savedUserId != localUserId || savedKind != KIND_GUEST || cloudLoggedIn) {
                store.putString(KEY_USER_ID, localUserId)
                store.putString(KEY_IDENTITY_KIND, KIND_GUEST)
                store.putBoolean(KEY_IS_LOGGED_IN, false)
            }
            localUserId
        }

        return LocalIdentity(
            activeUserId = activeUserId,
            localUserId = localUserId,
            kind = effectiveKind,
            isCloudSession = effectiveKind == IdentityKind.CLOUD
        )
    }

    private fun ensureLocalUserIdInternal(): String {
        val existing = store.getString(KEY_LOCAL_USER_ID)
        if (!existing.isNullOrBlank()) return existing
        val created = newLocalUserId()
        store.putString(KEY_LOCAL_USER_ID, created)
        return created
    }

    fun current(): LocalIdentity = ensureLocalIdentity()

    fun activeUserId(): String = ensureLocalIdentity().activeUserId

    /** 只读/按需生成本机身份，不改变当前激活身份。 */
    fun localUserId(): String = ensureLocalUserIdInternal()

    fun isCloudSession(): Boolean = ensureLocalIdentity().isCloudSession

    /** 云端登录成功后激活云身份；localUserId 保持不变，供登出回落。 */
    fun activateCloud(userId: String, loginId: String, token: String): LocalIdentity {
        val localUserId = ensureLocalUserIdInternal()
        store.putString(KEY_USER_ID, userId)
        store.putString(KEY_LOGIN_ID, loginId)
        if (token.isNotBlank()) store.putString(KEY_AUTH_TOKEN, token) else store.remove(KEY_AUTH_TOKEN)
        store.putBoolean(KEY_IS_LOGGED_IN, true)
        store.putString(KEY_IDENTITY_KIND, KIND_CLOUD)
        return LocalIdentity(
            activeUserId = userId,
            localUserId = localUserId,
            kind = IdentityKind.CLOUD,
            isCloudSession = true
        )
    }

    /**
     * 全量恢复后使用：把备份中的身份设为当前本地身份。
     * 不恢复 authToken；云端会话一律回到未登录的本地模式，数据仍可访问。
     */
    fun restoreLocalIdentity(userId: String): LocalIdentity {
        val target = userId.ifBlank { newLocalUserId() }
        store.putString(KEY_LOCAL_USER_ID, target)
        store.putString(KEY_USER_ID, target)
        store.putString(KEY_IDENTITY_KIND, KIND_GUEST)
        store.putBoolean(KEY_IS_LOGGED_IN, false)
        store.remove(KEY_AUTH_TOKEN)
        store.remove(KEY_LOGIN_ID)
        return LocalIdentity(
            activeUserId = target,
            localUserId = target,
            kind = IdentityKind.GUEST,
            isCloudSession = false
        )
    }

    /**
     * 只清云会话，不删除任何业务数据。
     *
     * 关键：把"当前正在使用的身份"提升为本地身份，而不是回落到最初生成的 localUserId。
     * 访客登录云端后数据已迁移到云 id 名下，若登出回落到最初 local id，用户会看到空工作区。
     */
    fun clearCloudSession(): LocalIdentity {
        val promoted = store.getString(KEY_USER_ID)
            ?.takeIf { it.isNotBlank() }
            ?: ensureLocalUserIdInternal()
        store.putString(KEY_LOCAL_USER_ID, promoted)
        store.remove(KEY_AUTH_TOKEN)
        store.remove(KEY_LOGIN_ID)
        store.putBoolean(KEY_IS_LOGGED_IN, false)
        store.putString(KEY_IDENTITY_KIND, KIND_GUEST)
        store.putString(KEY_USER_ID, promoted)
        return LocalIdentity(
            activeUserId = promoted,
            localUserId = promoted,
            kind = IdentityKind.GUEST,
            isCloudSession = false
        )
    }
}
