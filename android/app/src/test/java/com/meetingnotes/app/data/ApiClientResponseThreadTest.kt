package com.meetingnotes.app.data

import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody
import okio.Buffer
import okio.BufferedSource
import okio.Source
import okio.Timeout
import okio.buffer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.net.SocketTimeoutException
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

/** No request reaches the network; the body stays lazy until ApiClient consumes it. */
class ApiClientResponseThreadTest {
    private val server = "https://server.example"

    @Test fun ordinaryApiReadsAndClosesBodyAwayFromCaller() = checkResponse(
        """{"device_id":"synthetic-device","name":"Synthetic","role":"main","user_id":"9001"}""",
    ) { api ->
        assertEquals("synthetic-device", api.me().deviceId)
    }

    @Test fun pairingReadsAndClosesBodyAwayFromCaller() = checkResponse(
        """{"device_id":"synthetic-device","token":"synthetic-token","role":"main","user_id":"9001"}""",
    ) { api ->
        assertEquals("synthetic-device", api.pair(server, "SYNTHETIC", "Synthetic").deviceId)
    }

    @Test fun accountRequestReadsAndClosesBodyAwayFromCaller() = checkResponse("{}") { api ->
        api.logoutAccount(server, "synthetic-account-session")
    }

    @Test fun noteDownloadReadsAndClosesBodyAwayFromCaller() = checkResponse("synthetic note") { api ->
        assertArrayEquals("synthetic note".toByteArray(), api.downloadNoteFile("synthetic-note", "summary.md"))
    }

    @Test fun processingRequestReadsAndClosesBodyAwayFromCaller() = checkResponse("{}") { api ->
        api.cancelProcessing("synthetic-recording")
    }

    @Test fun uploadClosesUnreadBodyAwayFromCaller() = checkResponse("{}", requireRead = false) { api ->
        api.uploadChunk("synthetic-recording", 0, byteArrayOf(1, 2, 3), "synthetic-sha")
    }

    @Test fun bodyReadTimeoutIsSafeClosesBodyAndRetainsPairing() = onCallerThread { caller ->
        val prefs = MemoryPreferences()
        val settings = pairedSettings(prefs)
        val before = prefs.all
        val body = ThreadCheckedBody("unused", caller, failOnRead = true)
        val requests = AtomicInteger()
        val api = ApiClient(settings, responseClient(body, requests))

        try {
            api.me()
            fail("Expected the lazy response body to time out")
        } catch (error: ApiException) {
            assertEquals(NetworkPolicy.connectionError(SocketTimeoutException()), error.message)
            assertEquals(0, error.statusCode)
            assertFalse(error.toString().contains("synthetic-private-detail"))
        }

        assertSame(caller, Thread.currentThread())
        assertEquals(1, requests.get())
        assertTrue("The response body must actually be read", body.reads.get() > 0)
        assertEquals("A failed body read must still close its source", 1, body.closes.get())
        assertTrue(settings.isPaired)
        assertEquals(before, prefs.all)
    }

    private fun checkResponse(
        payload: String,
        requireRead: Boolean = true,
        call: suspend (ApiClient) -> Unit,
    ) = onCallerThread { caller ->
        val settings = pairedSettings(MemoryPreferences())
        val body = ThreadCheckedBody(payload, caller)
        val requests = AtomicInteger()
        call(ApiClient(settings, responseClient(body, requests)))
        assertSame("ApiClient must return to the caller's dispatcher", caller, Thread.currentThread())
        assertEquals(1, requests.get())
        if (requireRead) assertTrue("The response body must actually be read", body.reads.get() > 0)
        assertEquals("The response source must close exactly once", 1, body.closes.get())
        assertTrue(settings.isPaired)
    }

    private fun pairedSettings(prefs: MemoryPreferences) = SettingsStore(
        prefs, encryptToken = { "test-encrypted:$it" }, decryptToken = { it.removePrefix("test-encrypted:") },
    ).apply {
        savePairing(server, "synthetic-token", "synthetic-device", "Synthetic", userId = "9001")
    }

    private fun responseClient(body: ResponseBody, requests: AtomicInteger): OkHttpClient =
        OkHttpClient.Builder().addInterceptor { chain ->
            requests.incrementAndGet()
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                .code(200).message("Synthetic").body(body).build()
        }.build()

    private fun onCallerThread(block: suspend (Thread) -> Unit) {
        Executors.newSingleThreadExecutor { task ->
            Thread(task, "api-response-caller").apply { isDaemon = true }
        }.asCoroutineDispatcher().use { dispatcher ->
            runBlocking(dispatcher) { block(Thread.currentThread()) }
        }
    }

    private class ThreadCheckedBody(
        payload: String,
        private val caller: Thread,
        private val failOnRead: Boolean = false,
    ) : ResponseBody() {
        val reads = AtomicInteger()
        val closes = AtomicInteger()
        private val bytes = Buffer().writeUtf8(payload)
        private val size = bytes.size
        private val lazySource = object : Source {
            override fun read(sink: Buffer, byteCount: Long): Long {
                assertNotSame("Response body read on the caller's thread", caller, Thread.currentThread())
                reads.incrementAndGet()
                if (failOnRead) throw SocketTimeoutException("synthetic-private-detail")
                return bytes.read(sink, byteCount)
            }

            override fun timeout(): Timeout = Timeout.NONE

            override fun close() {
                assertNotSame("Response body closed on the caller's thread", caller, Thread.currentThread())
                closes.incrementAndGet()
                bytes.clear()
            }
        }.buffer()

        override fun contentType() = "application/json; charset=utf-8".toMediaType()
        override fun contentLength(): Long = size
        override fun source(): BufferedSource = lazySource
    }
}
