package com.meetingnotes.app.data

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AccountModelsTest {
    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun `old server responses retain original owner`() {
        val pair = json.decodeFromString<PairResponse>(
            """{"device_id":"phone-1","token":"device-secret","role":"phone"}"""
        )
        val me = json.decodeFromString<MeResponse>(
            """{"device_id":"phone-1","name":"Test phone","role":"phone"}"""
        )
        assertEquals(LEGACY_USER_ID, pair.userId)
        assertEquals(LEGACY_USER_ID, me.userId)
    }

    @Test
    fun `account and device responses carry the same owner`() {
        val account = json.decodeFromString<AccountSession>(
            """{"user":{"id":"1001","username":"alice","display_name":"Alice"},"token":"account-secret","expires_at":"2026-12-18T00:00:00Z","token_type":"Bearer"}"""
        )
        val pair = json.decodeFromString<PairResponse>(
            """{"device_id":"phone-1","user_id":"1001","token":"device-secret","role":"phone"}"""
        )
        val me = json.decodeFromString<MeResponse>(
            """{"device_id":"phone-1","name":"Test phone","user_id":"1001","role":"phone"}"""
        )
        assertEquals(account.user.id, pair.userId)
        assertEquals(account.user.id, me.userId)
        assertEquals("Alice", account.user.displayName)
        assertFalse(account.toString().contains("account-secret"))
        assertTrue(account.toString().contains("[redacted]"))
    }

    @Test
    fun `local scope allows only the same normalized server and owner`() {
        val scope = LocalDataScope.key(" server.example/ ", "1001")
        assertTrue(LocalDataScope.permits(scope, "https://server.example", "1001"))
        assertFalse(LocalDataScope.permits(scope, "https://server.example", "1002"))
        assertFalse(LocalDataScope.permits(scope, "https://other.example", "1001"))
        assertFalse(LocalDataScope.permits(scope, "http://server.example", "1001"))
        assertTrue(LocalDataScope.permits("", "https://server.example", "1001"))
        assertFalse(LocalDataScope.key("https://server.example/a", "2") ==
            LocalDataScope.key("https://server.example", "12"))
    }

    @Test(expected = IllegalArgumentException::class)
    fun `empty owner is rejected even on a fresh install`() {
        LocalDataScope.permits("", "https://server.example", "")
    }

    @Test
    fun `ordinary account IDs must be decimal digits while legacy sentinel remains accepted`() {
        assertTrue(UserIdValidation.isNumeric("1001"))
        assertTrue(UserIdValidation.isAllowed(LEGACY_USER_ID))
        assertFalse(UserIdValidation.isAllowed("user-a"))
        assertRejectedId { LocalDataScope.key("https://server.example", "user-a") }
        assertRejectedId {
            json.decodeFromString<AccountSession>(
                """{"user":{"id":"user-a"},"token":"t","expires_at":"2026-12-18T00:00:00Z"}"""
            )
        }
    }

    private fun assertRejectedId(block: () -> Unit) {
        try {
            block()
            org.junit.Assert.fail("Expected invalid account ID to be rejected")
        } catch (_: IllegalArgumentException) {
            // expected
        }
    }
}
