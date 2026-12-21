package com.meetingnotes.app.data

import android.os.SystemClock
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.UUID
import java.util.concurrent.TimeUnit

@Serializable
data class RecordingClockAnchor(
    val receipt: String,
    @SerialName("boot_id") val bootId: String? = null,
    @SerialName("received_elapsed_ms") val receivedElapsedMs: Long,
    @SerialName("recording_started_elapsed_ms") val recordingStartedElapsedMs: Long,
    @SerialName("recording_ended_elapsed_ms") val recordingEndedElapsedMs: Long? = null,
)

@Serializable
private data class RecordingClockProbe(
    @SerialName("wall_ms") val wallMs: Long,
    @SerialName("elapsed_ms") val elapsedMs: Long,
    @SerialName("boot_id") val bootId: String,
)
@Serializable private data class RecordingClockReceipt(val receipt: String)

/** Capture-time receipt stays in process; it cannot be reused after reboot. */
class RecordingClock(private val settings: SettingsStore) {
    private data class Sample(val owner: String, val token: String, val wall: Long, val elapsed: Long, val received: Long, val receipt: String)
    @Volatile private var sample: Sample? = null
    private val bootId = UUID.randomUUID().toString()
    private val json = Json { ignoreUnknownKeys = true }
    private val http = OkHttpClient.Builder().connectTimeout(3, TimeUnit.SECONDS)
        .readTimeout(3, TimeUnit.SECONDS).callTimeout(4, TimeUnit.SECONDS)
        .followRedirects(false).followSslRedirects(false).retryOnConnectionFailure(false).build()

    suspend fun refresh() = withContext(Dispatchers.IO) {
        val owner: String
        val token: String
        val server: String
        synchronized(settings) {
            if (!settings.isPaired) return@withContext
            owner = settings.localDataOwnerScope
            token = settings.token
            server = NetworkPolicy.requestServerUrl(settings.serverUrl)
        }
        if (NetworkPolicy.validate(server) != null) return@withContext
        val wall = System.currentTimeMillis()
        val elapsed = SystemClock.elapsedRealtime()
        try {
            val request = Request.Builder().url("$server/api/v1/recording-clock")
                .header("Authorization", "Bearer $token")
                .post(json.encodeToString(RecordingClockProbe(wall, elapsed, bootId)).toRequestBody("application/json".toMediaType())).build()
            http.newCall(request).execute().use { response ->
                val received = SystemClock.elapsedRealtime()
                if (response.code == 401) settings.invalidateAuthentication(token)
                if (!response.isSuccessful || received-elapsed !in 0..3000) return@use
                val body = response.body ?: return@use
                if (body.contentLength() > 8192) return@use
                val source = body.source()
                if (source.request(8193)) return@use
                val raw = source.readByteArray()
                val receipt = json.decodeFromString<RecordingClockReceipt>(raw.decodeToString()).receipt
                synchronized(settings) {
                    if (settings.isPaired && settings.token == token && settings.localDataOwnerScope == owner)
                        sample = Sample(owner,token,wall,elapsed,received,receipt)
                }
            }
        } catch (_: Exception) { /* Recording remains available; classification degrades explicitly. */ }
    }

    fun capture(wallMs: Long, elapsedMs: Long): RecordingClockAnchor? {
        val current = sample ?: return null
        synchronized(settings) {
            if (!settings.isPaired || settings.token != current.token || settings.localDataOwnerScope != current.owner) return null
        }
        if (elapsedMs-current.received !in 0..6*3600000L ||
            kotlin.math.abs(wallMs-current.wall-(elapsedMs-current.elapsed)) > 2000L) return null
        return RecordingClockAnchor(receipt=current.receipt,bootId=bootId,
            receivedElapsedMs=current.received,recordingStartedElapsedMs=elapsedMs)
    }
}
