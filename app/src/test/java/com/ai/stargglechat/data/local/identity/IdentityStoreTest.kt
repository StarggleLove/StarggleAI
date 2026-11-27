package com.ai.stargglechat.data.local.identity

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

private class FakeKeyValueStore : IdentityKeyValueStore {
    private val strings = mutableMapOf<String, String>()
    private val booleans = mutableMapOf<String, Boolean>()

    override fun getString(key: String): String? = strings[key]
    override fun putString(key: String, value: String) { strings[key] = value }
    override fun remove(key: String) { strings.remove(key) }
    override fun getBoolean(key: String, default: Boolean): Boolean = booleans[key] ?: default
    override fun putBoolean(key: String, value: Boolean) { booleans[key] = value }

    fun seedString(key: String, value: String) { strings[key] = value }
    fun seedBoolean(key: String, value: Boolean) { booleans[key] = value }
}

class IdentityStoreTest {

    @Test
    fun `fresh install creates stable guest identity`() {
        val store = IdentityStore(FakeKeyValueStore())

        val first = store.ensureLocalIdentity()
        val second = store.ensureLocalIdentity()

        assertEquals(IdentityKind.GUEST, first.kind)
        assertFalse(first.isCloudSession)
        assertTrue(first.localUserId.startsWith("local_"))
        assertEquals(first.localUserId, first.activeUserId)
        assertEquals(first.localUserId, second.localUserId)
        assertEquals(first.activeUserId, second.activeUserId)
    }

    @Test
    fun `logout keeps the current cloud workspace visible in local mode`() {
        val store = IdentityStore(FakeKeyValueStore())
        val local = store.ensureLocalIdentity().localUserId

        val cloud = store.activateCloud("90001", "me@example.com", "token-1")
        assertEquals(IdentityKind.CLOUD, cloud.kind)
        assertTrue(cloud.isCloudSession)
        assertEquals("90001", cloud.activeUserId)
        assertEquals(local, cloud.localUserId)

        val back = store.clearCloudSession()
        assertEquals(IdentityKind.GUEST, back.kind)
        assertFalse(back.isCloudSession)
        // 登出后提升当前身份为本地身份，避免数据迁移到云 id 后本地模式看到空工作区
        assertEquals("90001", back.activeUserId)
        assertEquals("90001", back.localUserId)
    }

    @Test
    fun `logout before any cloud login stays on the original local id`() {
        val store = IdentityStore(FakeKeyValueStore())
        val local = store.ensureLocalIdentity().localUserId

        val back = store.clearCloudSession()

        assertEquals(local, back.activeUserId)
        assertEquals(local, back.localUserId)
        assertEquals(IdentityKind.GUEST, back.kind)
    }

    @Test
    fun `legacy logged-in install keeps cloud user id`() {
        val fake = FakeKeyValueStore()
        fake.seedString(IdentityStore.KEY_USER_ID, "12345")
        fake.seedBoolean(IdentityStore.KEY_IS_LOGGED_IN, true)
        val store = IdentityStore(fake)

        val identity = store.ensureLocalIdentity()

        assertEquals(IdentityKind.CLOUD, identity.kind)
        assertTrue(identity.isCloudSession)
        assertEquals("12345", identity.activeUserId)
        assertTrue(identity.localUserId.startsWith("local_"))
    }

    @Test
    fun `stale cloud kind without session falls back to local id`() {
        val fake = FakeKeyValueStore()
        fake.seedString(IdentityStore.KEY_USER_ID, "12345")
        fake.seedString(IdentityStore.KEY_IDENTITY_KIND, IdentityStore.KIND_CLOUD)
        fake.seedBoolean(IdentityStore.KEY_IS_LOGGED_IN, false)
        val store = IdentityStore(fake)

        val identity = store.ensureLocalIdentity()

        assertEquals(IdentityKind.GUEST, identity.kind)
        assertFalse(identity.isCloudSession)
        assertEquals(identity.localUserId, identity.activeUserId)
    }

    @Test
    fun `local user id survives store recreation`() {
        val fake = FakeKeyValueStore()
        val first = IdentityStore(fake).ensureLocalIdentity().localUserId
        val reopened = IdentityStore(fake).ensureLocalIdentity()

        assertEquals(first, reopened.localUserId)
        assertEquals(first, reopened.activeUserId)
    }
}
