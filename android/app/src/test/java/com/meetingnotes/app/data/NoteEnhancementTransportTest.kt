package com.meetingnotes.app.data

import kotlinx.coroutines.runBlocking
import okhttp3.MediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody
import okhttp3.ResponseBody.Companion.toResponseBody
import okhttp3.MediaType.Companion.toMediaType
import okio.Buffer
import okio.BufferedSource
import okio.ForwardingSource
import okio.buffer
import org.junit.Assert.*
import org.junit.Test

class NoteEnhancementTransportTest {
    private val server = "https://synthetic.invalid/meeting"

    private inner class Harness {
        val settings = SettingsStore(MemoryPreferences(), encryptToken = { "encrypted:$it" }, decryptToken = { it.removePrefix("encrypted:") })
        val requests = mutableListOf<Request>()
        var status = 200
        var body: () -> ResponseBody = { byteArrayOf(1, 2, 3).toResponseBody() }
        val transport: NoteEnhancementTransport

        init {
            settings.savePairing(server, "first-token", "first-device", "A", userId = "1001")
            transport = NoteEnhancementTransport(settings, OkHttpClient.Builder().addInterceptor { chain ->
                requests += chain.request()
                Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(status).message("Synthetic").body(body()).build()
            }.build())
        }

        fun renew(token: String = "new-token") = settings.savePairing(server, token, "new-device", "A", userId = "1001")
    }

    @Test fun imageRequestKeepsDeploymentPrefixAndCapturedCredential() = runBlocking {
        val h = Harness()
        assertArrayEquals(byteArrayOf(1, 2, 3), h.transport.image("img_synthetic1"))
        val request = h.requests.single()
        assertEquals("/meeting/api/v1/images/img_synthetic1", request.url.encodedPath)
        assertEquals("true", request.url.queryParameter("thumbnail"))
        assertEquals("Bearer first-token", request.header("Authorization"))
    }

    @Test fun questionHistoryUsesOwnerSessionAndStableCursorQuery() = runBlocking {
        val h = Harness()
        h.body = {
            """{"current_revision":"rev-current","highlight_deleted":false,"items":[{"question_id":"nq-2","highlight_id":"hl-1","revision":"rev-old","question":"旧问题","state":"uncertain","answer":"","citations":[],"created_at":"2026-12-20T03:00:00Z","stale":true}],"has_more":true,"next_cursor":"nq-2"}"""
                .toByteArray().toResponseBody()
        }
        val page = h.transport.loadQuestionHistory("job-1", "hl-1", limit = 20, cursor = "nq-3")
        val request = h.requests.single()
        assertEquals("/meeting/api/v1/notes/job-1/highlights/hl-1/questions", request.url.encodedPath)
        assertEquals("20", request.url.queryParameter("limit"))
        assertEquals("nq-3", request.url.queryParameter("cursor"))
        assertEquals("Bearer first-token", request.header("Authorization"))
        assertEquals("rev-current", page.currentRevision)
        assertTrue(page.items.single().stale)
        assertEquals("uncertain", page.items.single().state)
        assertEquals("旧问题", page.items.single().question)
        assertEquals("nq-2", page.nextCursor)
        assertTrue(page.hasMore)
    }

    @Test fun questionHistoryRejectsUnboundedPageSizeBeforeRequest() = runBlocking {
        val h = Harness()
        try {
            h.transport.loadQuestionHistory("job-1", "hl-1", limit = 51)
            fail("Expected invalid page size")
        } catch (_: IllegalArgumentException) {
            assertTrue(h.requests.isEmpty())
        }
    }

    @Test fun streamingQuestionReadsTokenEventsAndFinalResultOnce() = runBlocking {
        val h = Harness()
        h.body = {
            ("event: token\ndata: {\"text\":\"完整\"}\n\n" +
                "event: token\ndata: {\"text\":\"答案\"}\n\n" +
                "event: done\ndata: {\"result\":{\"question_id\":\"nq-synthetic\",\"state\":\"succeeded\",\"answer\":\"完整答案\",\"citations\":[\"高亮原句\"]}}\n\n")
                .toResponseBody("text/event-stream; charset=utf-8".toMediaType())
        }
        val deltas = mutableListOf<String>()
        val result = h.transport.askStreaming("job-1", NoteLearningDraft(
            highlightId = "hl-1", revision = "a".repeat(64), question = "为什么？", requestId = "request-1",
        )) { deltas += it }
        assertEquals(listOf("完整", "答案"), deltas)
        assertEquals("完整答案", result.answer)
        assertEquals("succeeded", result.state)
        assertEquals(listOf("高亮原句"), result.citations)
        val request = h.requests.single()
        assertEquals("/meeting/api/v1/notes/job-1/highlights/hl-1/question/stream", request.url.encodedPath)
        assertEquals("text/event-stream", request.header("Accept"))
        assertEquals("Bearer first-token", request.header("Authorization"))
        val body = Buffer()
        request.body?.writeTo(body)
        val payload = body.readUtf8()
        assertTrue(payload.contains("\"revision\":\"${"a".repeat(64)}\""))
        assertTrue(payload.contains("\"question\":\"为什么？\""))
        assertTrue(payload.contains("\"request_id\":\"request-1\""))
    }

    @Test fun streamingQuestionRequiresTerminalDoneEvent() = runBlocking {
        val h = Harness()
        h.body = { "event: token\ndata: {\"text\":\"部分\"}\n\n".toResponseBody("text/event-stream".toMediaType()) }
        try {
            h.transport.askStreaming("job-1", NoteLearningDraft(
                highlightId = "hl-1", revision = "a".repeat(64), question = "问题", requestId = "request-1",
            )) { }
            fail("Expected incomplete stream rejection")
        } catch (failure: NoteEnhancementException) {
            assertEquals(502, failure.status)
        }
    }

    @Test fun streamingQuestionDoesNotRetryRejectedRequest() = runBlocking {
        val h = Harness()
        h.status = 503
        try {
            h.transport.askStreaming("job-1", NoteLearningDraft(
                highlightId = "hl-1", revision = "a".repeat(64), question = "问题", requestId = "request-1",
            )) { }
            fail("Expected service unavailable")
        } catch (failure: NoteEnhancementException) {
            assertEquals(503, failure.status)
            assertEquals(1, h.requests.size)
        }
    }

    @Test fun confirmedUnauthorizedLocksCurrentLoginWithoutReadingErrorBody() = runBlocking {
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
            h.transport.image("img_synthetic1")
            fail("Expected unauthorized")
        } catch (failure: NoteEnhancementException) {
            assertEquals(401, failure.status)
            assertFalse(h.settings.isPaired)
        }
    }

    @Test fun lateUnauthorizedCannotRevokeRenewedTokenOrReplacementDevice() = runBlocking {
        for (token in listOf("new-token", "first-token")) {
            val h = Harness()
            h.status = 401
            h.body = { h.renew(token); "ignored".toResponseBody() }
            try {
                h.transport.image("img_synthetic1")
                fail("Expected stale response to be discarded")
            } catch (_: PersonalSyncSessionChangedException) {
                assertTrue(h.settings.isPaired)
                assertEquals(token, h.settings.token)
                assertEquals("new-device", h.settings.deviceId)
            }
        }
    }

    @Test fun imageReadAcrossSessionChangeDiscardsSuccess() = runBlocking {
        for (token in listOf("new-token", "first-token")) {
            val h = Harness()
            h.body = { readingBody { h.renew(token) } }
            try {
                h.transport.image("img_synthetic1")
                fail("Expected old image response to be discarded")
            } catch (_: PersonalSyncSessionChangedException) {
                assertTrue(h.settings.isPaired)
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
            override fun contentLength(): Long = -1
            override fun source(): BufferedSource = source
        }
    }
}
