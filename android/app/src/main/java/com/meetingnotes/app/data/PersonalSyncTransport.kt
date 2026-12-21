package com.meetingnotes.app.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerializationException
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

interface PersonalSyncTransport {
    val ownerScope: String
    /** A quick check; persistent changes must use withCurrentSession instead. */
    fun requireCurrentSession()
    /** Validate and commit under the same lock used for pairing and server changes. */
    fun <T> withCurrentSession(block: () -> T): T
    suspend fun submit(operation: PersonalSyncOperation): PersonalSyncReceipt
    suspend fun pull(since: Long, cursor: String? = null, limit: Int = 200): PersonalSyncPage
    /** A scoped pull must be explicitly supported and echoed by the server. */
    suspend fun pullScoped(kind: String, since: Long, cursor: String? = null, limit: Int = 200): PersonalSyncPage =
        throw PersonalSyncTransportException(404)
    suspend fun get(kind: String, objectId: String): PersonalSyncItem
}

class PersonalSyncConflictException(val conflict: PersonalSyncConflict) :
    IOException("同步内容发生冲突，请保留本机修改并核对服务器版本")

class PersonalSyncSessionChangedException : IOException("账号或服务器连接已变化，个人同步已暂停")

class PersonalSyncTransportException(val statusCode: Int = 0) : IOException(when (statusCode) {
    401 -> "连接凭据已失效，个人同步已暂停"
    403 -> "当前设备无权同步这些资料"
    404 -> "服务器尚不支持个人同步，或同步对象已不可用"
    409 -> "服务器未提供完整的冲突资料，请保留本机修改"
    422 -> "服务器未接受同步资料格式，原资料已保留"
    429 -> "同步请求较频繁，请稍后重试"
    in 300..399 -> "服务器地址发生重定向，个人同步已暂停"
    in 500..599 -> "服务器暂时无法提供个人同步，请稍后重试"
    else -> "个人同步连接未完成，请检查网络后重试"
})

/** Credentials are memory only and deliberately absent from diagnostic strings. */
internal class PersonalSyncSession(
    val serverUrl: String,
    val userId: String,
    val ownerScope: String,
    val credential: String,
    val deviceId: String,
) {
    fun sameAs(other: PersonalSyncSession): Boolean = serverUrl == other.serverUrl &&
        userId == other.userId && ownerScope == other.ownerScope &&
        credential == other.credential && deviceId == other.deviceId

    override fun toString(): String = "PersonalSyncSession(captured)"
}

internal fun capturePersonalSyncTransport(settings: SettingsStore): CapturedPersonalSyncTransport {
    fun snapshot(): PersonalSyncSession? = try { synchronized(settings) {
        if (!settings.isPaired) return@synchronized null
        val server = SettingsStore.normalizeUrl(settings.serverUrl)
        val owner = settings.deviceUserId
        val scope = settings.localDataOwnerScope
        val token = settings.token
        val device = settings.deviceId
        if (server.isBlank() || owner.isBlank() || scope.isBlank()) return@synchronized null
        if (scope != LocalDataScope.key(server, owner) || token.isBlank()) return@synchronized null
        if (!settings.isPaired || SettingsStore.normalizeUrl(settings.serverUrl) != server ||
            settings.deviceUserId != owner || settings.localDataOwnerScope != scope ||
            settings.token != token || settings.deviceId != device) return@synchronized null
        PersonalSyncSession(server, owner, scope, token, device)
    } } catch (_: RuntimeException) { null }
    val captured = snapshot() ?: throw PersonalSyncTransportException(401)
    return CapturedPersonalSyncTransport(captured, ::snapshot, sessionLock = settings,
        onUnauthorized = { settings.invalidateAuthentication(captured.credential) })
}

private val personalSyncHttpClient by lazy {
    OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .callTimeout(45, TimeUnit.SECONDS)
        .followRedirects(false)
        .followSslRedirects(false)
        .retryOnConnectionFailure(false)
        .build()
}

/** A transport belongs to exactly one captured server, owner and device token. */
internal class CapturedPersonalSyncTransport(
    private val session: PersonalSyncSession,
    private val currentSession: () -> PersonalSyncSession?,
    httpClient: OkHttpClient = personalSyncHttpClient,
    private val sessionLock: Any = Any(),
    private val onUnauthorized: () -> Unit = {},
) : PersonalSyncTransport {
    override val ownerScope: String get() = session.ownerScope
    private val json = Json { ignoreUnknownKeys = true; explicitNulls = false; encodeDefaults = true }
    private val mediaType = "application/json; charset=utf-8".toMediaType()
    private val root: HttpUrl = validatedRoot(session)
    private val client = httpClient.newBuilder()
        .followRedirects(false)
        .followSslRedirects(false)
        .retryOnConnectionFailure(false)
        .addNetworkInterceptor { chain ->
            // Recheck after DNS/connection waits, immediately before network I/O.
            requireCurrentSession()
            val request = chain.request()
            if (request.url.scheme != root.scheme || request.url.host != root.host || request.url.port != root.port ||
                request.header("Authorization") != "Bearer ${session.credential}") {
                throw PersonalSyncSessionChangedException()
            }
            chain.proceed(request)
        }
        .build()

    override fun requireCurrentSession() {
        val current = try { currentSession() } catch (_: RuntimeException) { null }
        if (current == null || !session.sameAs(current)) throw PersonalSyncSessionChangedException()
    }

    override fun <T> withCurrentSession(block: () -> T): T = synchronized(sessionLock) {
        requireCurrentSession()
        block()
    }

    override suspend fun submit(operation: PersonalSyncOperation): PersonalSyncReceipt {
        operation.validate()
        val request = requestUrl("operations").let { url ->
            request(url).post(json.encodeToString(operation).toRequestBody(mediaType)).build()
        }
        val raw = execute(request)
        if (raw.first == 409) {
            val conflict = decodeConflict(raw.second)
            conflict.current?.let { personalSyncRequire(it.kind == operation.kind && it.objectId == operation.objectId) }
            requireCurrentSession()
            throw PersonalSyncConflictException(conflict)
        }
        ensureSuccess(raw.first)
        val receipt = decode<PersonalSyncReceipt>(raw.second).validate()
        personalSyncRequire(receipt.item.kind == operation.kind && receipt.item.objectId == operation.objectId)
        personalSyncRequire(receipt.item.revision > operation.baseRevision)
        personalSyncRequire((receipt.item.deletedAt != null) == (operation.action == "delete"))
        requireCurrentSession()
        return receipt
    }

    override suspend fun pullScoped(kind: String, since: Long, cursor: String?, limit: Int): PersonalSyncPage {
        personalSyncRequire(kind in setOf("semester", "course", "lesson", "profile", "source_profile"))
        return pull(since, cursor, limit, expectedScope = kind)
    }

    override suspend fun pull(since: Long, cursor: String?, limit: Int): PersonalSyncPage =
        pull(since, cursor, limit, expectedScope = null)

    private suspend fun pull(since: Long, cursor: String?, limit: Int, expectedScope: String?): PersonalSyncPage {
        validatePersonalSyncRevision(since)
        personalSyncRequire(limit in 1..200 && (cursor == null || cursor.isNotBlank() && cursor.length <= 1024))
        val url = requestUrl().newBuilder().addQueryParameter("since", since.toString())
            .addQueryParameter("limit", limit.toString()).apply {
                expectedScope?.let { addQueryParameter("kind", it) }
                cursor?.let { addQueryParameter("cursor", it) }
            }.build()
        val raw = execute(request(url).get().build())
        if (raw.first == 409) {
            val conflict = decodeConflict(raw.second)
            personalSyncRequire(conflict.current == null)
            requireCurrentSession()
            throw PersonalSyncConflictException(conflict)
        }
        ensureSuccess(raw.first)
        val page = decode<PersonalSyncPage>(raw.second).validate(since, expectedScope)
        personalSyncRequire(page.items.size <= limit)
        requireCurrentSession()
        return page
    }

    override suspend fun get(kind: String, objectId: String): PersonalSyncItem {
        validatePersonalSyncKey(kind, objectId)
        val raw = execute(request(requestUrl("objects", kind, objectId)).get().build())
        ensureSuccess(raw.first)
        val item = decode<PersonalSyncItem>(raw.second).validate()
        personalSyncRequire(item.kind == kind && item.objectId == objectId)
        requireCurrentSession()
        return item
    }

    private fun requestUrl(vararg segments: String): HttpUrl = root.newBuilder().apply {
        segments.forEach { addPathSegment(it) }
    }.build()

    private fun request(url: HttpUrl): Request.Builder {
        requireCurrentSession()
        return Request.Builder().url(url).header("Authorization", "Bearer ${session.credential}")
    }

    /** Fixed same-server publication paths share the captured credentials and guard. */
    internal suspend fun publicationRequest(
        method: String,
        pathSegments: List<String> = emptyList(),
        query: Map<String, String> = emptyMap(),
        body: String? = null,
    ): Pair<Int, String> {
        personalSyncRequire(pathSegments.size <= 3 && pathSegments.all { Regex("[A-Za-z0-9][A-Za-z0-9._:-]{0,99}").matches(it) })
        val fixedRoute = when (method) {
            "POST" -> pathSegments.size == 2 && pathSegments[1] == "publications" && query.isEmpty()
            "GET" -> when (pathSegments.size) {
                0 -> query.keys.all { it in setOf("limit", "cursor") }
                1 -> query.isEmpty()
                3 -> pathSegments[1] == "publications" &&
                    pathSegments[2].toLongOrNull()?.let { it in 1L..PERSONAL_SYNC_MAX_REVISION } == true && query.isEmpty()
                else -> false
            }
            else -> false
        }
        personalSyncRequire(fixedRoute)
        personalSyncRequire((method == "POST") == (body != null))
        body?.let { personalSyncRequire(it.toByteArray(Charsets.UTF_8).size <= SEMESTER_PUBLICATION_MAX_REQUEST_BYTES) }
        val url = root.newBuilder().apply {
            removePathSegment(root.pathSize - 1)
            addPathSegment("personal-semesters")
            pathSegments.forEach { addPathSegment(it) }
            query.forEach { (key, value) -> addQueryParameter(key, value) }
        }.build()
        val builder = request(url)
        if (body == null) builder.get() else builder.post(body.toRequestBody(mediaType))
        return execute(builder.build(), maxBytes = 4L * 1024 * 1024)
    }

    private suspend fun execute(request: Request, maxBytes: Long = 8L * 1024 * 1024): Pair<Int, String> = withContext(Dispatchers.IO) {
        requireCurrentSession()
        val response = try {
            client.newCall(request).awaitPersonalSync()
        } catch (e: PersonalSyncSessionChangedException) {
            throw e
        } catch (_: IOException) {
            requireCurrentSession()
            throw PersonalSyncTransportException()
        }
        response.use {
            requireCurrentSession()
            if (it.code == 401) {
                // The callback checks the captured credential under the pairing lock.
                // A stale device response must never invalidate a renewed login.
                onUnauthorized()
                throw PersonalSyncTransportException(401)
            }
            // Error response bodies may contain rejected personal input. Only a
            // structured 409 is read; other statuses use fixed safe messages.
            if (!it.isSuccessful && it.code != 409) throw PersonalSyncTransportException(it.code)
            val body = it.body ?: throw PersonalSyncTransportException(502)
            if (body.contentLength() > maxBytes) throw PersonalSyncTransportException(502)
            val text = try {
                val source = body.source()
                if (source.request(maxBytes + 1)) throw PersonalSyncTransportException(502)
                source.readUtf8()
            } catch (e: PersonalSyncTransportException) {
                throw e
            } catch (_: IOException) {
                requireCurrentSession()
                throw PersonalSyncTransportException()
            }
            requireCurrentSession()
            it.code to text
        }
    }

    private fun ensureSuccess(code: Int) {
        if (code !in 200..299) throw PersonalSyncTransportException(code)
    }

    private inline fun <reified T> decode(value: String): T = try {
        json.decodeFromString<T>(value)
    } catch (_: SerializationException) {
        throw PersonalSyncTransportException(502)
    }

    private fun decodeConflict(value: String): PersonalSyncConflict {
        val conflict = try {
            val root = json.parseToJsonElement(value) as? JsonObject ?: throw PersonalSyncTransportException(409)
            val detail = root["detail"] as? JsonObject ?: root
            json.decodeFromString<PersonalSyncConflict>(detail.toString()).validate()
        } catch (_: SerializationException) {
            throw PersonalSyncTransportException(409)
        } catch (_: PersonalSyncValidationException) {
            throw PersonalSyncTransportException(409)
        }
        return conflict
    }

    private suspend fun Call.awaitPersonalSync(): Response = suspendCancellableCoroutine { continuation ->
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
        private fun validatedRoot(session: PersonalSyncSession): HttpUrl {
            personalSyncRequire(NetworkPolicy.validate(session.serverUrl) == null)
            val url = NetworkPolicy.requestServerUrl(session.serverUrl).toHttpUrlOrNull() ?: throw PersonalSyncValidationException()
            personalSyncRequire(url.username.isEmpty() && url.password.isEmpty() && url.query == null && url.fragment == null)
            personalSyncRequire(session.ownerScope == LocalDataScope.key(session.serverUrl, session.userId))
            personalSyncRequire(session.credential.isNotEmpty() && session.credential.length <= 8192 &&
                session.credential.all { it.code in 0x21..0x7e })
            return url.newBuilder().addPathSegments("api/v1/personal-sync").build()
        }
    }
}
