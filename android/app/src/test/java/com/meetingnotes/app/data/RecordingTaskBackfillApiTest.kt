package com.meetingnotes.app.data

import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RecordingTaskBackfillApiTest {
    @Test
    fun explicitBackfillUsesOwnerAuthenticatedPostWithNoCallerSuppliedContent() = runBlocking {
        val settings = SettingsStore(
            MemoryPreferences(), encryptToken = { it }, decryptToken = { it },
        ).apply { savePairing("https://server.example", "synthetic-token", "synthetic-device", "Synthetic", userId = "9001") }
        var requestPath = ""
        var requestMethod = ""
        var requestAuthorization: String? = null
        var requestBody: String? = null
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            requestPath = request.url.encodedPath
            requestMethod = request.method
            requestAuthorization = request.header("Authorization")
            requestBody = request.body?.let { body -> Buffer().also { buffer -> body.writeTo(buffer) }.readUtf8() }
            Response.Builder()
                .request(request)
                .protocol(Protocol.HTTP_1_1)
                .code(200)
                .message("Synthetic")
                .body("""{"recording_id":"rec_synthetic","note_id":"note_synthetic","created":2,"profile_revision":4,"idempotent":true}""".toResponseBody())
                .build()
        }.build()

        val result = ApiClient(settings, client).backfillRecordingTasks("rec_synthetic")

        assertEquals("/api/v1/recordings/rec_synthetic/tasks/backfill", requestPath)
        assertEquals("POST", requestMethod)
        assertEquals("Bearer synthetic-token", requestAuthorization)
        assertTrue(requestBody.isNullOrEmpty())
        assertEquals("rec_synthetic", result.recordingId)
        assertEquals("note_synthetic", result.noteId)
        assertEquals(2, result.created)
        assertEquals(4, result.profileRevision)
        assertTrue(result.idempotent)
    }
}
