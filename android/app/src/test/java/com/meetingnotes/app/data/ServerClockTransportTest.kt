package com.meetingnotes.app.data

import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

class ServerClockTransportTest {
    private val probe = "0123456789abcdef0123456789abcdef"
    private val base = 1_800_000_000_000L
    private fun session(
        server: String = "https://synthetic.invalid", token: String = "synthetic-clock-token",
        user: String = "9001", device: String = "synthetic-device",
    ) = ServerClockSession(server, user, LocalDataScope.key(server, user), token, device)
    private fun response(probe: String = this.probe) = ServerClockResponse(1, probe, base + 5_000L, "server_system_wall", false)

    private inner class Harness(
        val captured: ServerClockSession = session(),
        private val probeFactory: () -> String = { probe },
    ) {
        @Volatile var current: ServerClockSession? = captured
        val requests = CopyOnWriteArrayList<Request>()
        var clockReads = 0
        var beforeRead: (Int) -> Unit = {}
        var status = 200
        var unauthorized = 0
        var reply: (Request) -> ResponseBody = { Json.encodeToString(response(it.url.queryParameter("probe_id")!!)).toResponseBody() }
        val transport = CapturedServerClockTransport(captured, { current }, readClock = {
            val index = clockReads++
            beforeRead(index)
            ClockDeviceReading(base + index * 200L, 10_000L + index * 200L, "synthetic-instance")
        }, httpClient = OkHttpClient.Builder().addInterceptor { chain ->
            requests += chain.request()
            val body = reply(chain.request())
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(status).message("Synthetic")
                .body(body).build()
        }.build(), newProbe = probeFactory, onUnauthorized = { unauthorized++ })
    }

    @Test fun captureAndLocalReadingDoNotRequestNetwork() {
        val h = Harness()
        assertTrue(h.requests.isEmpty())
        assertEquals(h.captured.ownerScope, h.transport.ownerScope)
        h.transport.requireCurrentSession()
        assertEquals(10_000L, h.transport.currentReading().elapsedRealtimeMs)
        assertTrue(h.requests.isEmpty())
        assertFalse(h.captured.toString().contains("synthetic-clock-token"))
    }

    @Test fun oneExplicitRequestUsesCapturedRouteNonceCredentialAndNoCache() = runBlocking {
        val h = Harness()
        val measured = h.transport.measure() as ClockMeasurementResult.Accepted
        val estimate = measured.calibration.estimateAt(h.transport.ownerScope, h.transport.currentReading()) as ClockEstimateResult.Estimated
        assertEquals(200L, measured.calibration.roundTripMs)
        assertFalse(estimate.value.utcVerified)
        val request = h.requests.single()
        assertEquals("GET", request.method)
        assertEquals("/api/v1/clock", request.url.encodedPath)
        assertEquals(probe, request.url.queryParameter("probe_id"))
        assertEquals("Bearer synthetic-clock-token", request.header("Authorization"))
        assertTrue(request.header("Cache-Control")!!.contains("no-store"))
        assertEquals(3, h.clockReads)
    }

    @Test fun everyExplicitMeasurementGetsANewProbeAndNoAutomaticRetry() = runBlocking {
        var next = 0
        val h = Harness(probeFactory = { (next++).toString().padStart(32, '0') })
        h.transport.measure()
        h.transport.measure()
        assertEquals(2, h.requests.size)
        assertNotEquals(h.requests[0].url.queryParameter("probe_id"), h.requests[1].url.queryParameter("probe_id"))
    }

    @Test fun deploymentBasePathIsPreservedForClockMeasurement() = runBlocking {
        val h = Harness(captured = session(server = "https://synthetic.invalid/meeting"))
        h.transport.measure()
        assertEquals("/meeting/api/v1/clock", h.requests.single().url.encodedPath)
        assertEquals(probe, h.requests.single().url.queryParameter("probe_id"))
    }

    @Test fun confirmedUnauthorizedLocksOnlyTheCapturedSession() = runBlocking {
        val h = Harness()
        h.status = 401
        val error = failure<ServerClockTransportException> { h.transport.measure() }
        assertEquals(401, error.statusCode)
        assertEquals(1, h.unauthorized)

        val stale = Harness()
        stale.status = 401
        stale.reply = { stale.current = session(token = "renewed-token"); "ignored".toResponseBody() }
        failure<ServerClockSessionChangedException> { stale.transport.measure() }
        assertEquals(0, stale.unauthorized)
    }

    @Test fun tokenServerOwnerDeviceOrUnpairingChangeStopsBeforeTransmission() = runBlocking {
        val h = Harness()
        for (replacement in listOf(null, session(token = "renewed-token"), session(server = "https://other.invalid"),
            session(user = "9002"), session(device = "other-device"))) {
            h.current = replacement
            failure<ServerClockSessionChangedException> { h.transport.measure() }
            assertTrue(h.requests.isEmpty())
        }
    }

    @Test fun sessionChangeWhileServerRespondsDiscardsBothSuccessAndError() = runBlocking {
        for (status in listOf(200, 401, 503)) {
            val h = Harness()
            h.status = status
            h.reply = {
                h.current = session(token = "renewed-token")
                Json.encodeToString(response()).toResponseBody()
            }
            failure<ServerClockSessionChangedException> { h.transport.measure() }
            assertEquals(1, h.requests.size)
        }
    }

    @Test fun sessionChangeAtReceiveCannotPublishAnAcceptedSample() = runBlocking {
        val h = Harness()
        h.beforeRead = { index -> if (index == 1) h.current = session(device = "replacement-device") }
        failure<ServerClockSessionChangedException> { h.transport.measure() }
        assertEquals(1, h.requests.size)
    }

    @Test fun invalidLocallyGeneratedProbeStopsBeforeNetworkAndClockRead() = runBlocking {
        val h = Harness(probeFactory = { "private-input/invalid" })
        val error = failure<ServerClockTransportException> { h.transport.measure() }
        assertEquals(422, error.statusCode)
        assertFalse(error.toString().contains("private-input"))
        assertTrue(h.requests.isEmpty())
        assertEquals(0, h.clockReads)
    }

    @Test fun errorsAndRedirectsUseFixedTextWithoutReadingTheResponseBody() = runBlocking {
        for (code in listOf(301, 307, 401, 403, 404, 422, 429, 503)) {
            val h = Harness()
            h.status = code
            h.reply = { "synthetic-private-server-error".toResponseBody() }
            val error = failure<ServerClockTransportException> { h.transport.measure() }
            assertEquals(code, error.statusCode)
            assertFalse(error.toString().contains("synthetic-private"))
            assertEquals(1, h.requests.size)
            assertEquals(1, h.clockReads)
        }
    }

    @Test fun malformedIncompleteOrOversizedRepliesCannotProduceSamples() = runBlocking {
        val malformed = listOf("not-json-private-body", "{}",
            "{\"protocol_version\":1,\"probe_id\":\"$probe\",\"server_epoch_ms\":1800000000000,\"clock_source\":\"server_system_wall\"}",
            "x".repeat(4_097))
        for (raw in malformed) {
            val h = Harness()
            h.reply = { raw.toResponseBody() }
            val error = failure<ServerClockTransportException> { h.transport.measure() }
            assertEquals(502, error.statusCode)
            assertFalse(error.toString().contains("private-body"))
        }
    }

    @Test fun staleNonceAndClaimedUtcTrustStayRejectedByTheEstimator() = runBlocking {
        val h = Harness()
        h.reply = { Json.encodeToString(response("1".repeat(32))).toResponseBody() }
        assertEquals(ClockMeasurementResult.Rejected(ClockCalibrationIssue.PROBE_MISMATCH), h.transport.measure())
        h.reply = { Json.encodeToString(response().copy(utcVerified = true)).toResponseBody() }
        assertEquals(ClockMeasurementResult.Rejected(ClockCalibrationIssue.UNSUPPORTED_RESPONSE), h.transport.measure())
    }

    @Test fun slowMeasurementStillReturnsExplicitRejectionRatherThanCalibration() = runBlocking {
        val captured = session()
        var reads = 0
        val transport = CapturedServerClockTransport(captured, { captured }, readClock = {
            val elapsed = if (reads++ == 0) 0L else 3_001L
            ClockDeviceReading(base + elapsed, 10_000L + elapsed, "synthetic-instance")
        }, httpClient = OkHttpClient.Builder().addInterceptor { chain ->
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("Synthetic")
                .body(Json.encodeToString(response()).toResponseBody()).build()
        }.build(), newProbe = { probe })
        assertEquals(ClockMeasurementResult.Rejected(ClockCalibrationIssue.ROUND_TRIP_TOO_LONG), transport.measure())
    }

    @Test fun transportIoFailureIsSanitizedAndNotAutomaticallyRetried() = runBlocking {
        val h = Harness()
        h.reply = { throw IOException("private-origin-token") }
        val error = failure<ServerClockTransportException> { h.transport.measure() }
        assertEquals(0, error.statusCode)
        assertFalse(error.toString().contains("private-origin"))
        assertEquals(1, h.requests.size)
    }

    @Test fun cancellationPropagatesWithoutAnAcceptedSample() = runBlocking {
        val h = Harness()
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        h.reply = {
            entered.countDown()
            assertTrue(release.await(3, TimeUnit.SECONDS))
            Json.encodeToString(response()).toResponseBody()
        }
        val pending = async { h.transport.measure() }
        try {
            withTimeout(3_000L) { while (entered.count > 0L) yield() }
            pending.cancel()
            release.countDown()
            pending.cancelAndJoin()
            assertTrue(pending.isCancelled)
        } finally { release.countDown() }
    }

    @Test fun malformedOrCredentialBearingUrlsAndScopeMismatchFailLocally() {
        for (url in listOf("https://user:password@synthetic.invalid", "https://synthetic.invalid?query=private", "https://synthetic.invalid#fragment")) {
            val captured = session(server = url)
            try {
                CapturedServerClockTransport(captured, { captured }, { error("unexpected clock read") })
                fail("Invalid clock server accepted")
            } catch (_: ServerClockTransportException) { }
        }
        val captured = ServerClockSession("https://synthetic.invalid", "9001", "9002", "token", "device")
        try {
            CapturedServerClockTransport(captured, { captured }, { error("unexpected clock read") })
            fail("Mismatched owner accepted")
        } catch (_: ServerClockTransportException) { }
    }

    @Test fun atomicGuardPreventsAccountTransitionDuringCommit() {
        val captured = session()
        val current = AtomicReference<ServerClockSession?>(captured)
        val lock = Any()
        val transport = CapturedServerClockTransport(captured, { current.get() },
            { ClockDeviceReading(base, 10_000L, "synthetic-instance") }, sessionLock = lock)
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val transitionStarted = CountDownLatch(1)
        val transitioned = CountDownLatch(1)
        val committed = AtomicBoolean(false)
        val executor = Executors.newFixedThreadPool(2)
        try {
            val commit = executor.submit { transport.withCurrentSession {
                entered.countDown()
                assertTrue(release.await(3, TimeUnit.SECONDS))
                assertSame(captured, current.get())
                committed.set(true)
            } }
            assertTrue(entered.await(3, TimeUnit.SECONDS))
            val transition = executor.submit {
                transitionStarted.countDown()
                synchronized(lock) {
                    assertTrue(committed.get())
                    current.set(session(token = "renewed-token"))
                    transitioned.countDown()
                }
            }
            assertTrue(transitionStarted.await(3, TimeUnit.SECONDS))
            assertFalse(transitioned.await(100, TimeUnit.MILLISECONDS))
            release.countDown()
            commit.get(3, TimeUnit.SECONDS)
            transition.get(3, TimeUnit.SECONDS)
            var wrongCommit = false
            try { transport.withCurrentSession { wrongCommit = true }; fail("Old session committed") }
            catch (_: ServerClockSessionChangedException) { assertFalse(wrongCommit) }
        } finally { release.countDown(); executor.shutdownNow() }
    }

    private suspend inline fun <reified T : Throwable> failure(noinline block: suspend () -> Unit): T {
        try { block() } catch (error: Throwable) {
            if (error is T) return error
            throw error
        }
        throw AssertionError("Expected a fixed clock transport rejection")
    }
}
