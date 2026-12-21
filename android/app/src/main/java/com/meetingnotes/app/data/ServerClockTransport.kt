package com.meetingnotes.app.data

import android.os.SystemClock
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

interface ServerClockTransport {
    val ownerScope: String
    fun requireCurrentSession()
    fun <T> withCurrentSession(block: () -> T): T
    fun currentReading(): ClockDeviceReading
    /** One explicit observation; there are no retries, persistence or background requests. */
    suspend fun measure(): ClockMeasurementResult
}

class ServerClockSessionChangedException : IOException("账号或服务器连接已变化，旧时间测量已丢弃，请关闭后重新进入")

class ServerClockTransportException(val statusCode: Int = 0) : IOException(when (statusCode) {
    401 -> "连接凭据已失效，请重新连接后测量"
    403 -> "当前设备无权进行服务器时间测量"
    404 -> "服务器尚未提供时间测量，请更新服务器后重试"
    422 -> "服务器未接受此次时间测量格式，请重试"
    429 -> "时间测量较频繁，请稍后重试"
    502 -> "服务器时间测量回执无法确认，请重试"
    in 300..399 -> "服务器地址发生重定向，时间测量已停止"
    in 500..599 -> "服务器暂时无法提供时间测量，请稍后重试"
    else -> "时间测量未完成，请检查连接后重试"
})

/** Captured credentials stay in memory and never appear in diagnostic strings. */
internal class ServerClockSession(
    val serverUrl: String,
    val userId: String,
    val ownerScope: String,
    val credential: String,
    val deviceId: String,
) {
    fun sameAs(other: ServerClockSession): Boolean = serverUrl == other.serverUrl && userId == other.userId &&
        ownerScope == other.ownerScope && credential == other.credential && deviceId == other.deviceId
    override fun toString(): String = "ServerClockSession(captured)"
}

/** Capturing is local only. A fresh in-memory identity cannot survive process death or reboot. */
internal fun captureServerClockTransport(settings: SettingsStore): ServerClockTransport {
    fun snapshot(): ServerClockSession? = try { synchronized(settings) {
        if (!settings.isPaired) return@synchronized null
        val server = SettingsStore.normalizeUrl(settings.serverUrl)
        val user = settings.deviceUserId
        val owner = settings.localDataOwnerScope
        val token = settings.token
        val device = settings.deviceId
        if (server.isBlank() || user.isBlank() || owner.isBlank() || token.isBlank() || device.isBlank()) return@synchronized null
        if (owner != LocalDataScope.key(server, user)) return@synchronized null
        if (!settings.isPaired || SettingsStore.normalizeUrl(settings.serverUrl) != server ||
            settings.deviceUserId != user || settings.localDataOwnerScope != owner ||
            settings.token != token || settings.deviceId != device) return@synchronized null
        ServerClockSession(server, user, owner, token, device)
    } } catch (_: RuntimeException) { null }
    val captured = snapshot() ?: throw ServerClockTransportException(401)
    val instanceIdentity = UUID.randomUUID().toString()
    return CapturedServerClockTransport(captured, ::snapshot, readClock = {
        ClockDeviceReading(System.currentTimeMillis(), SystemClock.elapsedRealtime(), instanceIdentity)
    }, sessionLock = settings, onUnauthorized = { settings.invalidateAuthentication(captured.credential) })
}

private val serverClockHttpClient by lazy {
    OkHttpClient.Builder()
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(5, TimeUnit.SECONDS)
        .writeTimeout(5, TimeUnit.SECONDS)
        .callTimeout(8, TimeUnit.SECONDS)
        .followRedirects(false)
        .followSslRedirects(false)
        .retryOnConnectionFailure(false)
        .build()
}

internal class CapturedServerClockTransport(
    private val session: ServerClockSession,
    private val currentSession: () -> ServerClockSession?,
    private val readClock: () -> ClockDeviceReading,
    httpClient: OkHttpClient = serverClockHttpClient,
    private val newProbe: () -> String = { UUID.randomUUID().toString() },
    private val sessionLock: Any = Any(),
    private val onUnauthorized: () -> Unit = {},
) : ServerClockTransport {
    override val ownerScope: String get() = session.ownerScope
    private val json = Json { ignoreUnknownKeys = true }
    private val root: HttpUrl = validatedClockRoot(session)
    private val client = httpClient.newBuilder()
        .cache(null)
        .followRedirects(false)
        .followSslRedirects(false)
        .retryOnConnectionFailure(false)
        .callTimeout(8, TimeUnit.SECONDS)
        .addNetworkInterceptor { chain ->
            // Recheck after DNS and connection waits, immediately before network I/O.
            requireCurrentSession()
            val request = chain.request()
            if (request.url.scheme != root.scheme || request.url.host != root.host || request.url.port != root.port ||
                request.url.encodedPath != root.encodedPath || request.header("Authorization") != "Bearer ${session.credential}") {
                throw ServerClockSessionChangedException()
            }
            chain.proceed(request)
        }.build()

    override fun requireCurrentSession() {
        val current = try { currentSession() } catch (_: RuntimeException) { null }
        if (current == null || !session.sameAs(current)) throw ServerClockSessionChangedException()
    }

    override fun <T> withCurrentSession(block: () -> T): T = synchronized(sessionLock) {
        requireCurrentSession()
        block()
    }

    override fun currentReading(): ClockDeviceReading = readClock()

    override suspend fun measure(): ClockMeasurementResult = withContext(Dispatchers.IO) {
        requireCurrentSession()
        val probe = newProbe()
        if (!Regex("[A-Za-z0-9_-]{16,64}").matches(probe)) throw ServerClockTransportException(422)
        val request = Request.Builder().url(root.newBuilder().addQueryParameter("probe_id", probe).build())
            .header("Authorization", "Bearer ${session.credential}")
            .header("Cache-Control", "no-cache, no-store")
            .get().build()
        val sent = readClock()
        val response = try {
            client.newCall(request).awaitClockObservation()
        } catch (error: ServerClockSessionChangedException) {
            throw error
        } catch (_: IOException) {
            requireCurrentSession()
            throw ServerClockTransportException()
        }
        response.use {
            requireCurrentSession()
            if (it.code == 401) {
                onUnauthorized()
                throw ServerClockTransportException(401)
            }
            // Error bodies may contain rejected personal input; use fixed messages only.
            if (it.code != 200) throw ServerClockTransportException(it.code)
            val body = it.body ?: throw ServerClockTransportException(502)
            if (body.contentLength() > MAX_RESPONSE_BYTES || it.cacheResponse != null) throw ServerClockTransportException(502)
            val raw = try {
                val source = body.source()
                if (source.request(MAX_RESPONSE_BYTES + 1L)) throw ServerClockTransportException(502)
                source.readUtf8()
            } catch (error: ServerClockTransportException) {
                throw error
            } catch (_: IOException) {
                requireCurrentSession()
                throw ServerClockTransportException()
            }
            val received = readClock()
            val observation = try {
                json.decodeFromString<ServerClockResponse>(raw)
            } catch (_: SerializationException) {
                requireCurrentSession()
                throw ServerClockTransportException(502)
            }
            withCurrentSession { ServerClockEstimator.measure(ownerScope, probe, sent, received, observation) }
        }
    }

    private suspend fun Call.awaitClockObservation(): Response = suspendCancellableCoroutine { continuation ->
        enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                if (continuation.isActive) continuation.resumeWithException(e)
            }
            override fun onResponse(call: Call, response: Response) {
                if (continuation.isActive) continuation.resume(response) else response.close()
            }
        })
        continuation.invokeOnCancellation { cancel() }
    }

    companion object {
        private const val MAX_RESPONSE_BYTES = 4_096L
        private fun validatedClockRoot(session: ServerClockSession): HttpUrl {
            fun requireValid(valid: Boolean) { if (!valid) throw ServerClockTransportException(401) }
            requireValid(NetworkPolicy.validate(session.serverUrl) == null)
            val url = NetworkPolicy.requestServerUrl(session.serverUrl).toHttpUrlOrNull() ?: throw ServerClockTransportException(401)
            requireValid(url.username.isEmpty() && url.password.isEmpty() && url.query == null && url.fragment == null)
            requireValid(session.userId.isNotBlank() && session.deviceId.isNotBlank())
            requireValid(session.ownerScope == LocalDataScope.key(session.serverUrl, session.userId))
            requireValid(session.credential.isNotEmpty() && session.credential.length <= 8_192 &&
                session.credential.all { it.code in 0x21..0x7e })
            return url.newBuilder().addPathSegments("api/v1/clock").build()
        }
    }
}
