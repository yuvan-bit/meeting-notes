package com.meetingnotes.app.data

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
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

class OrganizationTransportTest {
    private val server = "https://synthetic.invalid/meeting"

    private inner class Harness {
        val settings = SettingsStore(MemoryPreferences(), encryptToken = { "encrypted:$it" }, decryptToken = { it.removePrefix("encrypted:") })
        val requests = mutableListOf<Request>()
        var status = 200
        var body: () -> ResponseBody = { "{\"items\":[]}".toResponseBody() }
        val transport: OrganizationTransport

        init {
            settings.savePairing(server, "first-token", "first-device", "A", userId = "1001")
            transport = OrganizationTransport(settings, OkHttpClient.Builder().addInterceptor { chain ->
                requests += chain.request()
                Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(status).message("Synthetic").body(body()).build()
            }.build())
        }

        fun renew(token: String = "new-token") = settings.savePairing(server, token, "new-device", "A", userId = "1001")
    }

    @Test fun archiveRequestKeepsDeploymentPrefixAndCapturedCredential() = runBlocking {
        val h = Harness()
        assertTrue(h.transport.archives().isEmpty())
        val request = h.requests.single()
        assertEquals("/meeting/api/v1/archives", request.url.encodedPath)
        assertEquals("200", request.url.queryParameter("limit"))
        assertEquals("0", request.url.queryParameter("offset"))
        assertEquals("Bearer first-token", request.header("Authorization"))
    }

    @Test fun classificationWriteCarriesRevisionAndStableLessonIdentity() = runBlocking {
        val h = Harness()
        h.body = { "{\"recording_id\":\"recording-1\",\"revision\":8,\"kind\":\"course\",\"locked\":true}".toResponseBody() }
        val current = RecordingClassification(recordingId = "recording-1", revision = 7)
        val lesson = OrganizationLesson(semesterId = "semester-1", lessonId = "lesson-2", title = "Synthetic", date = "2026-12-18")
        val result = h.transport.classify(current, "course", true, listOf(lesson))
        assertEquals(8L, result.revision)
        val request = h.requests.single()
        assertEquals("PUT", request.method)
        assertEquals("/meeting/api/v1/recordings/recording-1/classification", request.url.encodedPath)
        val payload = Json.parseToJsonElement(Buffer().also { requireNotNull(request.body).writeTo(it) }.readUtf8()).jsonObject
        assertEquals("7", payload.getValue("expected_revision").jsonPrimitive.content)
        assertEquals("true", payload.getValue("locked").jsonPrimitive.content)
        val course = payload.getValue("courses").jsonArray.single().jsonObject
        assertEquals("semester-1", course.getValue("semester_id").jsonPrimitive.content)
        assertEquals("lesson-2", course.getValue("lesson_id").jsonPrimitive.content)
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
            h.transport.archives()
            fail("Expected unauthorized")
        } catch (failure: ApiException) {
            assertEquals(401, failure.statusCode)
            assertFalse(h.settings.isPaired)
        }
    }

    @Test fun lateUnauthorizedCannotRevokeRenewedTokenOrReplacementDevice() = runBlocking {
        for (token in listOf("new-token", "first-token")) {
            val h = Harness()
            h.status = 401
            h.body = { h.renew(token); "ignored".toResponseBody() }
            try {
                h.transport.archives()
                fail("Expected stale response to be discarded")
            } catch (_: PersonalSyncSessionChangedException) {
                assertTrue(h.settings.isPaired)
                assertEquals(token, h.settings.token)
                assertEquals("new-device", h.settings.deviceId)
            }
        }
    }

    @Test fun responseReadAcrossSessionChangeDiscardsSuccessAndConflict() = runBlocking {
        for (status in listOf(200, 409)) for (token in listOf("new-token", "first-token")) {
            val h = Harness()
            h.status = status
            h.body = { readingBody { h.renew(token) } }
            try {
                h.transport.archives()
                fail("Expected response from the previous session to be discarded")
            } catch (_: PersonalSyncSessionChangedException) {
                assertTrue(h.settings.isPaired)
                assertEquals("new-device", h.settings.deviceId)
            }
        }
    }

    private fun readingBody(onRead: () -> Unit): ResponseBody {
        val buffer = Buffer().writeUtf8("{\"items\":[]}")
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
