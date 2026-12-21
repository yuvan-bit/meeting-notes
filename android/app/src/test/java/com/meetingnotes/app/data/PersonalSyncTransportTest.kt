package com.meetingnotes.app.data

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.Closeable
import java.net.InetAddress
import java.net.ServerSocket
import java.net.SocketException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

class PersonalSyncTransportTest {
    private val payload = Json.parseToJsonElement("""{"names":["合成名字"]}""") as JsonObject
    private fun operation() = PersonalSyncOperation("synthetic-op", "me", "profile", baseRevision = 0L, data = payload)
    private fun item(revision: Long = 1L) = PersonalSyncItem("profile", "me", revision, payload)
    private fun session(server: String = "https://synthetic.invalid", token: String = "synthetic-token") =
        PersonalSyncSession(server, "9001", LocalDataScope.key(server, "9001"), token, "synthetic-device")

    private inner class Harness(server: String = "https://synthetic.invalid") {
        val captured = session(server = server)
        @Volatile var current: PersonalSyncSession? = captured
        val requests = CopyOnWriteArrayList<Request>()
        val unauthorized = AtomicInteger(0)
        var reply: (Request) -> Pair<Int, String> = { 200 to Json.encodeToString(PersonalSyncReceipt(true, item(), 1L)) }
        val transport = CapturedPersonalSyncTransport(captured, { current }, OkHttpClient.Builder().addInterceptor { chain ->
            requests += chain.request()
            val (code, text) = reply(chain.request())
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(code).message("Synthetic")
                .body(text.toResponseBody()).build()
        }.build(), onUnauthorized = { unauthorized.incrementAndGet() })
    }

    @Test fun submitUsesCapturedOwnerTokenAndPreservesNormalizedStructuredReceipt() {
        runBlocking {
            val h = Harness()
            val receipt = h.transport.submit(operation())
            assertEquals(payload, receipt.item.data)
            assertEquals(h.captured.ownerScope, h.transport.ownerScope)
            val request = h.requests.single()
            assertEquals("https://synthetic.invalid/api/v1/personal-sync/operations", request.url.toString())
            assertEquals("Bearer synthetic-token", request.header("Authorization"))
            assertEquals("POST", request.method)
            assertFalse(h.captured.toString().contains("synthetic-token"))
        }
    }

    @Test fun confirmedUnauthorizedInvokesAuthenticationLockAndDoesNotReadPrivateErrorBody() {
        runBlocking {
            val h = Harness()
            h.reply = { 401 to "synthetic-private-body" }
            val rejected = failure<PersonalSyncTransportException> { h.transport.pull(0) }
            assertEquals(401, rejected.statusCode)
            assertEquals(1, h.unauthorized.get())
            assertFalse(rejected.toString().contains("synthetic-private-body"))
        }
    }

    @Test fun configuredBasePathIsPreservedForPersonalSyncAndSemesterPublications() {
        runBlocking {
            val h = Harness("https://synthetic.invalid/meeting")
            h.transport.submit(operation())
            h.transport.publicationRequest("GET")
            assertEquals(listOf(
                "/meeting/api/v1/personal-sync/operations",
                "/meeting/api/v1/personal-semesters",
            ), h.requests.map { it.url.encodedPath })
            assertTrue(h.requests.all { it.header("Authorization") == "Bearer synthetic-token" })
        }
    }

    @Test fun oldUnauthorizedResponseCannotLockAChangedSession() {
        runBlocking {
            val h = Harness()
            h.reply = { h.current = session(token = "renewed"); 401 to "ignored" }
            failure<PersonalSyncSessionChangedException> { h.transport.pull(0) }
            assertEquals(0, h.unauthorized.get())
        }
    }

    @Test fun conflictKeepsRemoteSnapshotAndErrorCodeInsteadOfOnlyExceptionText() {
        runBlocking {
            val h = Harness()
            h.reply = { 409 to """{"error":"revision_conflict","message":"synthetic-private-message","server_revision":2,"current":{"kind":"profile","object_id":"me","revision":2,"data":{"names":["远端合成名字"]}}}""" }
            val failure = failure<PersonalSyncConflictException> { h.transport.submit(operation()) }
            assertEquals("revision_conflict", failure.conflict.error)
            assertEquals(2L, failure.conflict.serverRevision)
            assertEquals(2L, failure.conflict.current?.revision)
            assertTrue(failure.conflict.current!!.data.toString().contains("远端合成名字"))
            assertFalse(failure.toString().contains("synthetic-private-message"))
        }
    }

    @Test fun cursorAheadFastApiDetailRemainsStructuredAndOpaqueCursorIsUrlEncoded() {
        runBlocking {
            val h = Harness()
            h.reply = { 409 to """{"detail":{"error":"cursor_ahead","server_revision":0}}""" }
            val result = failure<PersonalSyncConflictException> { h.transport.pull(2L, "opaque+cursor/=?", 1) }
            assertEquals("cursor_ahead", result.conflict.error)
            assertEquals(0L, result.conflict.serverRevision)
            assertEquals("opaque+cursor/=?", h.requests.single().url.queryParameter("cursor"))
            assertEquals("2", h.requests.single().url.queryParameter("since"))
        }
    }

    @Test fun changedTokenServerOrOwnerStopsBeforeAnyRequestAndBeforePersistence() {
        runBlocking {
            val h = Harness()
            val changed = listOf(
                null, session(token = "replacement-token"), session(server = "https://other.invalid"),
                PersonalSyncSession(h.captured.serverUrl, "9002", "9002-scope", "synthetic-token", "synthetic-device"),
            )
            for (current in changed) {
                h.current = current
                failure<PersonalSyncSessionChangedException> { h.transport.submit(operation()) }
                failure<PersonalSyncSessionChangedException> { h.transport.requireCurrentSession() }
            }
            assertTrue(h.requests.isEmpty())
            h.current = h.captured
            h.transport.submit(operation())
            h.current = session(token = "renewed-token")
            failure<PersonalSyncSessionChangedException> { h.transport.requireCurrentSession() }
        }
    }

    @Test fun sessionGuardKeepsPairingTransitionOutsideTheAtomicCommit() {
        val captured = session()
        val current = AtomicReference<PersonalSyncSession?>(captured)
        val sessionLock = Any()
        val transport = CapturedPersonalSyncTransport(captured, { current.get() }, sessionLock = sessionLock)
        val commitEntered = CountDownLatch(1)
        val releaseCommit = CountDownLatch(1)
        val transitionAttempted = CountDownLatch(1)
        val transitioned = CountDownLatch(1)
        val committed = AtomicBoolean(false)
        val executor = Executors.newFixedThreadPool(2)
        try {
            val commit = executor.submit<Int> {
                transport.withCurrentSession {
                    commitEntered.countDown()
                    assertTrue(releaseCommit.await(3, TimeUnit.SECONDS))
                    assertSame(captured, current.get())
                    committed.set(true)
                    42
                }
            }
            assertTrue(commitEntered.await(3, TimeUnit.SECONDS))
            val transition = executor.submit {
                transitionAttempted.countDown()
                synchronized(sessionLock) {
                    assertTrue(committed.get())
                    current.set(session(token = "replacement-token"))
                    transitioned.countDown()
                }
            }
            assertTrue(transitionAttempted.await(3, TimeUnit.SECONDS))
            assertFalse(transitioned.await(100, TimeUnit.MILLISECONDS))
            releaseCommit.countDown()
            assertEquals(42, commit.get(3, TimeUnit.SECONDS))
            transition.get(3, TimeUnit.SECONDS)
            assertEquals(0L, transitioned.count)
            var wrongCommitRan = false
            try {
                transport.withCurrentSession { wrongCommitRan = true }
                fail("Expected changed session to reject the commit")
            } catch (_: PersonalSyncSessionChangedException) {
                assertFalse(wrongCommitRan)
            }
        } finally {
            releaseCommit.countDown()
            executor.shutdownNow()
        }
    }

    @Test fun sessionChangeDuringSuccessOrConflictDiscardsTheResponse() {
        runBlocking {
            for (code in listOf(200, 409)) {
                val h = Harness()
                h.reply = {
                    h.current = session(token = "replacement-token")
                    code to if (code == 200) Json.encodeToString(PersonalSyncReceipt(true, item(), 1L))
                    else """{"error":"revision_conflict","current":null,"server_revision":0}"""
                }
                failure<PersonalSyncSessionChangedException> { h.transport.submit(operation()) }
                assertEquals(1, h.requests.size)
            }
        }
    }

    @Test fun nonConflictErrorsAndMalformedConflictNeverEchoRejectedInput() {
        runBlocking {
            for (code in listOf(401, 404, 409, 422, 503)) {
                val h = Harness()
                h.reply = { code to """{"detail":"synthetic-private-input"}""" }
                val result = failure<PersonalSyncTransportException> { h.transport.submit(operation()) }
                assertEquals(code, result.statusCode)
                assertFalse(result.toString().contains("synthetic-private-input"))
            }
        }
    }

    @Test fun wrongObjectOrTombstoneReceiptCannotAcknowledgeAnUnrelatedLocalOperation() {
        runBlocking {
            for (badItem in listOf(item().copy(objectId = "someone-else"), item().copy(data = null, deletedAt = "2026-12-17T00:00:00Z"))) {
                val h = Harness()
                h.reply = { 200 to Json.encodeToString(PersonalSyncReceipt(true, badItem, 1L)) }
                failure<PersonalSyncValidationException> { h.transport.submit(operation()) }
            }
            val h = Harness()
            h.reply = { 409 to Json.encodeToString(PersonalSyncConflict("revision_conflict", item().copy(objectId = "someone-else"), 1L)) }
            failure<PersonalSyncValidationException> { h.transport.submit(operation()) }
        }
    }

    @Test fun getChecksIdentityAndPageChecksRequestedLimitWithoutGlobalPolling() {
        runBlocking {
            val h = Harness()
            h.reply = { 200 to Json.encodeToString(item()) }
            assertEquals("me", h.transport.get("profile", "me").objectId)
            assertEquals("/api/v1/personal-sync/objects/profile/me", h.requests.single().url.encodedPath)
            h.reply = { 200 to Json.encodeToString(PersonalSyncPage(listOf(item(1L), item(2L)), 2L, null, 2L)) }
            failure<PersonalSyncValidationException> { h.transport.pull(0L, limit = 1) }
            h.reply = { 200 to Json.encodeToString(PersonalSyncPage(listOf(item(2L)), 2L, null, 2L)) }
            assertEquals(2L, h.transport.pull(1L).checkpointRevision)
            assertEquals(3, h.requests.size)
        }
    }

    @Test fun scopedPullRequiresServerEchoAndSendsKindFilter() {
        runBlocking {
            val h = Harness()
            h.reply = { 200 to Json.encodeToString(PersonalSyncPage(
                items = listOf(item(2L).copy(kind = "profile")), serverRevision = 5L,
                checkpointRevision = 5L, kindScope = "profile",
            )) }
            val page = h.transport.pullScoped("profile", since = 0L)
            assertEquals("profile", page.kindScope)
            assertEquals("profile", h.requests.single().url.queryParameter("kind"))

            h.reply = { 200 to Json.encodeToString(PersonalSyncPage(
                items = emptyList(), serverRevision = 6L, checkpointRevision = 6L,
            )) }
            failure<PersonalSyncValidationException> { h.transport.pullScoped("profile", since = 5L) }
        }
    }

    @Test fun malformedUrlsAndUnconfirmedPayloadFailBeforeTransmission() {
        runBlocking {
            val h = Harness()
            failure<PersonalSyncValidationException> { h.transport.submit(operation().copy(confirmed = false)) }
            failure<PersonalSyncValidationException> { h.transport.get("profile", "../me") }
            failure<PersonalSyncValidationException> { h.transport.pull(-1L) }
            failure<PersonalSyncValidationException> { h.transport.pull(0L, cursor = " ") }
            for (server in listOf("https://user:password@synthetic.invalid", "https://synthetic.invalid?host=other", "https://synthetic.invalid#fragment")) {
                failure<PersonalSyncValidationException> {
                    val bad = session(server)
                    CapturedPersonalSyncTransport(bad, { bad })
                }
            }
            assertTrue(h.requests.isEmpty())
        }
    }

    @Test fun redirectsDoNotSendCredentialsOrPayloadToAnotherAddress() {
        assumeTrue(NetworkPolicy.allowsCleartext)
        LoopbackResponseServer(200).use { target ->
            LoopbackResponseServer(307, "http://127.0.0.1:${target.port}/trap").use { origin ->
                runBlocking {
                    val captured = session("http://127.0.0.1:${origin.port}")
                    val transport = CapturedPersonalSyncTransport(captured, { captured })
                    assertEquals(307, failure<PersonalSyncTransportException> { transport.submit(operation()) }.statusCode)
                    origin.awaitResponse()
                    assertEquals(1, origin.requestCount.get())
                    assertEquals(0, target.requestCount.get())
                }
            }
        }
    }

    /** One local fixed response using only classes on the Android JVM test path. */
    private class LoopbackResponseServer(code: Int, location: String? = null) : Closeable {
        private val server = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))
        private val executor = Executors.newSingleThreadExecutor()
        val port: Int get() = server.localPort
        val requestCount = AtomicInteger()
        private val response = executor.submit {
            try {
                server.accept().use { socket ->
                    socket.soTimeout = 3_000
                    requestCount.incrementAndGet()
                    val input = socket.getInputStream().buffered()
                    val header = StringBuilder()
                    while (!header.endsWith("\r\n\r\n")) {
                        val next = input.read()
                        check(next >= 0 && header.length < 16 * 1024)
                        header.append(next.toChar())
                    }
                    val length = header.toString().lineSequence().firstOrNull {
                        it.startsWith("Content-Length:", ignoreCase = true)
                    }?.substringAfter(":")?.trim()?.toInt() ?: 0
                    check(length in 0..64 * 1024)
                    repeat(length) { check(input.read() >= 0) }
                    val status = if (code == 307) "Temporary Redirect" else "OK"
                    val wire = buildString {
                        append("HTTP/1.1 ").append(code).append(" ").append(status).append("\r\n")
                        location?.let { append("Location: ").append(it).append("\r\n") }
                        append("Content-Length: 0\r\nConnection: close\r\n\r\n")
                    }
                    socket.getOutputStream().write(wire.toByteArray(Charsets.US_ASCII))
                    socket.getOutputStream().flush()
                }
            } catch (e: SocketException) {
                if (!server.isClosed) throw e
            }
        }
        fun awaitResponse() { response.get(3, TimeUnit.SECONDS) }
        override fun close() {
            server.close()
            executor.shutdownNow()
        }
    }

    private suspend inline fun <reified T : Throwable> failure(block: suspend () -> Unit): T {
        try { block() } catch (e: Throwable) {
            if (e is T) return e
            throw e
        }
        throw AssertionError("Expected ${T::class.java.simpleName}")
    }
}
