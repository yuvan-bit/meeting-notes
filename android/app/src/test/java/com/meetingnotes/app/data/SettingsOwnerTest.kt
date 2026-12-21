package com.meetingnotes.app.data

import android.content.SharedPreferences
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class SettingsOwnerTest {
    private val server = "https://server.example"

    @Test
    fun `old paired install retains owner through disconnect and restart`() {
        val prefs = MemoryPreferences(mapOf("server_url" to server, "device_token" to "old-token"))
        val settings = testSettings(prefs)
        assertTrue(settings.isPaired)
        assertEquals(LocalDataScope.key(server, LEGACY_USER_ID), settings.localDataOwnerScope)
        settings.clearPairing()
        val restarted = testSettings(prefs)
        assertFalse(restarted.isPaired)
        assertRejected { restarted.savePairing(server, "b-token", "b-device", "B", userId = "1002") }
        assertEquals("", restarted.token)
        restarted.savePairing(server + "/", "restored-token", "a-device", "A")
        assertTrue(restarted.isPaired)
        assertEquals(LEGACY_USER_ID, restarted.deviceUserId)
    }

    @Test
    fun `previously disconnected old install also protects retained files`() {
        val settings = testSettings(MemoryPreferences(mapOf("server_url" to server)))
        assertFalse(settings.isPaired)
        assertRejected { settings.requirePairingOwner(server, "1002") }
        settings.requirePairingOwner(server, LEGACY_USER_ID)
    }

    @Test
    fun `fresh install binds once and refuses another account or server`() {
        val prefs = MemoryPreferences()
        val settings = testSettings(prefs)
        settings.savePairing(server, "a-token", "a-device", "A", userId = "1001")
        assertTrue(settings.isPaired)
        settings.clearPairing()
        assertRejected { settings.savePairing(server, "b-token", "b-device", "B", userId = "1002") }
        assertRejected { settings.savePairing("https://other.example", "a-token", "a-device", "A", userId = "1001") }
        assertEquals(LocalDataScope.key(server, "1001"), settings.localDataOwnerScope)
        assertEquals("", settings.token)
        settings.savePairing(server, "a-new-token", "a-new-device", "A", userId = "1001")
        assertTrue(testSettings(prefs).isPaired)
        assertEquals("1001", testSettings(prefs).deviceUserId)
    }

    @Test
    fun `failed ownership persistence never activates new credentials`() {
        val prefs = MemoryPreferences().apply { failCommit = true }
        val settings = testSettings(prefs)
        try {
            settings.savePairing(server, "a-token", "a-device", "A", userId = "1001")
            fail("Expected durable ownership failure")
        } catch (_: IllegalStateException) {
            assertFalse(settings.isPaired)
            assertEquals("", settings.token)
            assertFalse(prefs.contains("device_user_id"))
        }
    }

    @Test
    fun `mismatched stored pairing cannot be used for uploads`() {
        val prefs = MemoryPreferences(mapOf(
            "server_url" to server,
            "device_token" to "b-token",
            "device_user_id" to "1002",
            "local_data_owner_scope" to LocalDataScope.key(server, "1001"),
        ))
        val settings = testSettings(prefs)
        assertFalse(settings.isPaired)
        runBlocking {
            try {
                ApiClient(settings).uploadChunk("foreign-recording", 0, byteArrayOf(1), "not-sent")
                fail("Expected upload to stop before a network request")
            } catch (e: ApiException) {
                assertEquals(401, e.statusCode)
            }
        }
    }

    private fun assertRejected(block: () -> Unit) {
        try {
            block()
            fail("Expected cross-account connection rejection")
        } catch (e: LocalDataOwnerMismatch) {
            assertEquals(LOCAL_DATA_OWNER_MESSAGE, e.message)
        }
    }

    @Test
    fun `known revocation locks business entry across restart without discarding owner or cached profile`() {
        val prefs = MemoryPreferences()
        val settings = testSettings(prefs)
        settings.savePairing(server, "a-token", "a-device", "A", userId = "1001")
        settings.cacheAccountProfile(AccountProfile(nickname = "A", userId = "1001", school = "Example"))
        settings.invalidateAuthentication("stale-token")
        assertTrue(settings.isPaired)
        settings.invalidateAuthentication("a-token")
        assertFalse(settings.isPaired)
        assertFalse(settings.authenticationState.value)
        val restart = testSettings(prefs)
        assertFalse(restart.isPaired)
        assertEquals("1001", restart.deviceUserId)
        assertEquals("Example", restart.cachedAccountProfile()?.school)
        restart.savePairing(server, "new-token", "new-device", "A", userId = "1001")
        assertTrue(restart.authenticationState.value)
        assertEquals("A", restart.cachedAccountProfile()?.nickname)
    }

    @Test
    fun `keystore failure never writes a plaintext fallback or activates new credentials`() {
        val prefs = MemoryPreferences()
        val settings = SettingsStore(prefs, encryptToken = { null }, decryptToken = { null })
        try {
            settings.savePairing(server, "private-token", "device", "A", userId = "1001")
            fail("Expected secure-storage failure")
        } catch (_: IllegalStateException) {
            assertFalse(settings.isPaired)
            assertFalse(prefs.contains("device_token"))
            assertFalse(prefs.contains("device_token_encrypted"))
        }
    }

    private fun testSettings(prefs: SharedPreferences) = SettingsStore(
        prefs, encryptToken = { "test-encrypted:$it" }, decryptToken = { it.removePrefix("test-encrypted:") },
    )
}

/** A complete in-memory preference implementation; no Android keystore is required. */
internal class MemoryPreferences(initial: Map<String, Any> = emptyMap()) : SharedPreferences {
    private val values = initial.toMutableMap()
    var failCommit = false
    override fun getAll(): MutableMap<String, *> = values.toMutableMap()
    override fun getString(key: String?, defValue: String?): String? = values[key] as? String ?: defValue
    override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? =
        (values[key] as? Set<*>)?.filterIsInstance<String>()?.toMutableSet() ?: defValues
    override fun getInt(key: String?, defValue: Int): Int = values[key] as? Int ?: defValue
    override fun getLong(key: String?, defValue: Long): Long = values[key] as? Long ?: defValue
    override fun getFloat(key: String?, defValue: Float): Float = values[key] as? Float ?: defValue
    override fun getBoolean(key: String?, defValue: Boolean): Boolean = values[key] as? Boolean ?: defValue
    override fun contains(key: String?): Boolean = values.containsKey(key)
    override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) {}
    override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) {}
    override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
        private val pending = mutableMapOf<String, Any?>()
        private var clearAll = false
        override fun putString(key: String?, value: String?): SharedPreferences.Editor = set(key, value)
        override fun putStringSet(key: String?, values: MutableSet<String>?): SharedPreferences.Editor = set(key, values?.toSet())
        override fun putInt(key: String?, value: Int): SharedPreferences.Editor = set(key, value)
        override fun putLong(key: String?, value: Long): SharedPreferences.Editor = set(key, value)
        override fun putFloat(key: String?, value: Float): SharedPreferences.Editor = set(key, value)
        override fun putBoolean(key: String?, value: Boolean): SharedPreferences.Editor = set(key, value)
        override fun remove(key: String?): SharedPreferences.Editor = set(key, null)
        override fun clear(): SharedPreferences.Editor = apply { clearAll = true }
        private fun set(key: String?, value: Any?): SharedPreferences.Editor = apply {
            requireNotNull(key)
            pending[key] = value
        }
        override fun commit(): Boolean {
            apply()
            return !failCommit
        }
        override fun apply() {
            if (clearAll) values.clear()
            pending.forEach { (key, value) ->
                if (value == null) values.remove(key) else values[key] = value
            }
        }
    }
}
