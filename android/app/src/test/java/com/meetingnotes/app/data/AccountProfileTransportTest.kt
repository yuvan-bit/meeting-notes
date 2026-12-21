package com.meetingnotes.app.data

import kotlinx.coroutines.runBlocking
import okhttp3.MediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import okio.BufferedSource
import okio.ForwardingSource
import okio.buffer
import org.junit.Assert.*
import org.junit.Test

class AccountProfileTransportTest {
    private val server = "https://synthetic.invalid/meeting"

    private inner class Harness {
        val settings = SettingsStore(MemoryPreferences(), encryptToken = { "encrypted:$it" }, decryptToken = { it.removePrefix("encrypted:") })
        val requests = mutableListOf<Request>()
        var status = 200
        var body: () -> ResponseBody = { byteArrayOf(1, 2, 3).toResponseBody() }
        val transport: AccountProfileTransport

        init {
            settings.savePairing(server, "first-token", "first-device", "A", userId = "1001")
            transport = AccountProfileTransport(settings, OkHttpClient.Builder().addInterceptor { chain ->
                requests += chain.request()
                Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(status).message("Synthetic").body(body()).build()
            }.build())
        }

        fun renew(token: String = "new-token", device: String = "new-device") =
            settings.savePairing(server, token, device, "A", userId = "1001")
    }

    @Test fun imageRequestKeepsDeploymentPrefixAndCapturedCredential() = runBlocking {
        val h = Harness()
        assertArrayEquals(byteArrayOf(1, 2, 3), h.transport.image("image-1"))
        assertEquals("/meeting/api/v1/images/image-1", h.requests.single().url.encodedPath)
        assertEquals("true", h.requests.single().url.queryParameter("thumbnail"))
        assertEquals("Bearer first-token", h.requests.single().header("Authorization"))
    }

    @Test fun sessionChangeDuringImageReadDiscardsBytesIncludingSameTokenDeviceReplacement() = runBlocking {
        for (sameToken in listOf(false, true)) {
            val h = Harness()
            h.body = { readingBody { h.renew(token = if (sameToken) "first-token" else "new-token") } }
            try {
                h.transport.image("image-1")
                fail("Expected late image response to be discarded")
            } catch (_: PersonalSyncSessionChangedException) {
                assertTrue(h.settings.isPaired)
                assertEquals("new-device", h.settings.deviceId)
            }
        }
    }

    @Test fun confirmedUnauthorizedLocksCurrentLoginWithoutReadingPrivateError() = runBlocking {
        val h = Harness()
        h.status = 401
        h.body = { object : ResponseBody() {
            private val unread = object : ForwardingSource(Buffer()) {
                override fun read(sink: Buffer, byteCount: Long): Long = error("Private error body was read")
            }.buffer()
            override fun contentType(): MediaType? = null
            override fun contentLength(): Long = 100
            override fun source(): BufferedSource = unread
        } }
        try {
            h.transport.image("image-1")
            fail("Expected unauthorized")
        } catch (failure: ApiException) {
            assertEquals(401, failure.statusCode)
            assertFalse(h.settings.isPaired)
        }
    }

    @Test fun lateUnauthorizedCannotRevokeRenewedCredentials() = runBlocking {
        for (token in listOf("new-token", "first-token")) {
            val h = Harness()
            h.status = 401
            h.body = { h.renew(token = token); "ignored".toResponseBody() }
            try {
                h.transport.image("image-1")
                fail("Expected stale response to be discarded")
            } catch (_: PersonalSyncSessionChangedException) {
                assertTrue(h.settings.isPaired)
                assertEquals(token, h.settings.token)
                assertEquals("new-device", h.settings.deviceId)
            }
        }
    }

    private fun readingBody(onRead: () -> Unit): ResponseBody {
        val buffer = Buffer().write(byteArrayOf(1, 2, 3))
        var first = true
        val source = object : ForwardingSource(buffer) {
            override fun read(sink: Buffer, byteCount: Long): Long {
                if (first) { first = false; onRead() }
                return super.read(sink, byteCount)
            }
        }.buffer()
        return object : ResponseBody() {
            override fun contentType(): MediaType? = null
            override fun contentLength(): Long = 3
            override fun source(): BufferedSource = source
        }
    }
}
