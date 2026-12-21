package com.meetingnotes.app.data

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneOffset

class AccountInvitesTest {
    private val json = Json { ignoreUnknownKeys = true }
    private val server = "https://server.example"

    @Test
    fun `invite list and creation payloads decode without exposing raw code`() {
        val list = json.decodeFromString<AccountInviteList>(
            """{"invites":[{"id":"inv_1","created_at":"2026-12-21T10:00:00Z","expires_at":"2026-12-28T10:00:00Z","revoked_at":null,"used_at":null,"max_uses":1,"used_count":0,"status":"active","token_hash":"must-be-ignored"}],"active_limit":3,"daily_limit":5,"remaining_active":2,"remaining_daily":4}"""
        )
        assertEquals(1, list.invites.size)
        assertEquals("inv_1", list.invites[0].id)
        assertEquals("active", list.invites[0].status)
        assertEquals(1, list.invites[0].maxUses)
        assertEquals(2, list.remainingActive)
        assertEquals(4, list.remainingDaily)
        assertNull(list.invites[0].revokedAt)

        val created = json.decodeFromString<AccountInviteCreated>(
            """{"invite":{"id":"inv_2","code":"lx_inv_synthetic-code","created_at":"2026-12-21T10:00:00Z","expires_at":"2026-12-28T10:00:00Z","revoked_at":null,"used_at":null,"max_uses":1,"used_count":0,"status":"active"}}"""
        ).invite
        assertEquals("lx_inv_synthetic-code", created.code)
        assertEquals("inv_2", created.id)
        assertFalse(created.toString().contains("lx_inv_synthetic-code"))
        assertTrue(created.toString().contains("[redacted]"))
    }

    @Test
    fun `status labels and expiry formatting are user readable`() {
        assertEquals("可用", inviteStatusLabel("active"))
        assertEquals("已用完", inviteStatusLabel("used"))
        assertEquals("已过期", inviteStatusLabel("expired"))
        assertEquals("已撤销", inviteStatusLabel("revoked"))
        assertEquals("状态未知", inviteStatusLabel("something-new"))
        assertEquals("12-28 15:30", formatInviteExpiry("2026-12-28T15:30:00Z", ZoneOffset.UTC))
        assertEquals("2026-12-28 15:3", formatInviteExpiry("2026-12-28 15:3", ZoneOffset.UTC))
    }

    @Test
    fun `invite endpoints use device auth and expected methods`() = runBlocking {
        val calls = mutableListOf<Triple<String, String, String?>>()
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            calls += Triple(
                request.method,
                request.url.encodedPath,
                request.header("Authorization"),
            )
            val path = request.url.encodedPath
            val (code, body) = when {
                request.method == "GET" -> 200 to
                    """{"invites":[],"active_limit":3,"daily_limit":5,"remaining_active":3,"remaining_daily":5}"""
                request.method == "POST" -> 201 to
                    """{"invite":{"id":"inv_9","code":"lx_inv_new","created_at":"2026-12-21T10:00:00Z","expires_at":"2026-12-28T10:00:00Z","max_uses":1,"used_count":0,"status":"active"}}"""
                else -> 204 to ""
            }
            assertTrue(path == "/api/v1/accounts/invites" || path.startsWith("/api/v1/accounts/invites/"))
            Response.Builder()
                .request(request)
                .protocol(Protocol.HTTP_1_1)
                .code(code)
                .message("Synthetic")
                .body(body.toResponseBody(null))
                .build()
        }.build()
        val prefs = MemoryPreferences()
        val settings = SettingsStore(
            prefs, encryptToken = { "test-encrypted:$it" }, decryptToken = { it.removePrefix("test-encrypted:") },
        ).apply {
            savePairing(server, "synthetic-token", "synthetic-device", "Synthetic", userId = "9001")
        }
        val api = ApiClient(settings, client)

        val listed = api.listAccountInvites()
        assertEquals(3, listed.remainingActive)
        val created = api.createAccountInvite().invite
        assertEquals("lx_inv_new", created.code)
        api.revokeAccountInvite("inv_9")

        assertEquals(
            listOf(
                Triple("GET", "/api/v1/accounts/invites", "Bearer synthetic-token"),
                Triple("POST", "/api/v1/accounts/invites", "Bearer synthetic-token"),
                Triple("DELETE", "/api/v1/accounts/invites/inv_9", "Bearer synthetic-token"),
            ),
            calls,
        )
    }
}
