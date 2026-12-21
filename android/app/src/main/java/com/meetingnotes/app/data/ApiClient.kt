package com.meetingnotes.app.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import com.meetingnotes.app.data.chat.ChatBatchRequest
import com.meetingnotes.app.data.chat.ChatBatchResponse
import com.meetingnotes.app.data.chat.ChatBatchStatus
import com.meetingnotes.app.data.chat.ChatSourceCreate
import com.meetingnotes.app.data.chat.ChatSourceItem
import com.meetingnotes.app.data.chat.ChatSourceList
import com.meetingnotes.app.data.chat.DeviceHealthList
import com.meetingnotes.app.data.chat.DeviceHealthReport
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.jsonObject
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.File
import java.io.IOException
import java.net.URLEncoder
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

class ApiException(message: String, val statusCode: Int = 0) : IOException(message)

private fun encodePathSegment(value: String): String =
    URLEncoder.encode(value, "UTF-8").replace("+", "%20")

class ApiClient internal constructor(private val settings: SettingsStore, private val client: OkHttpClient) {
    constructor(settings: SettingsStore) : this(settings, OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(180, TimeUnit.SECONDS)
        .writeTimeout(180, TimeUnit.SECONDS)
        .retryOnConnectionFailure(true)
        .build())

    private val json = Json {
        ignoreUnknownKeys = true
        explicitNulls = false
        encodeDefaults = true
    }

    private val uploadClient = client.newBuilder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .writeTimeout(60, TimeUnit.SECONDS)
        .callTimeout(180, TimeUnit.SECONDS)
        .build()

    private val downloadClient = client.newBuilder()
        .readTimeout(300, TimeUnit.SECONDS)
        .build()

    // Login credentials and one-use codes stay on the explicitly entered host.
    private val accountClient = client.newBuilder()
        .followRedirects(false)
        .followSslRedirects(false)
        .retryOnConnectionFailure(false)
        .callTimeout(40, TimeUnit.SECONDS)
        .build()

    private val processingClient = accountClient.newBuilder()
        .callTimeout(25, TimeUnit.SECONDS)
        .build()

    private val jsonMedia = "application/json; charset=utf-8".toMediaType()
    private val binaryMedia = "application/octet-stream".toMediaType()

    suspend fun pair(
        serverUrl: String,
        code: String,
        deviceName: String,
        deviceKind: String? = null,
    ): PairResponse {
        val url = NetworkPolicy.requestServerUrl(SettingsStore.normalizeUrl(serverUrl))
        NetworkPolicy.validate(url)?.let { throw ApiException(it) }
        val payload = json.encodeToString(
            PairRequest(
                code = code.trim().uppercase(),
                deviceName = deviceName.trim(),
                deviceKind = deviceKind,
            )
        )
        val request = Request.Builder()
            .url("$url/api/v1/pair")
            .post(payload.toRequestBody(jsonMedia))
            .build()
        val body = withResponse(request, authenticated = false, http = accountClient) {
            it.body?.string().orEmpty()
        }
        return json.decodeFromString(body)
    }

    suspend fun loginAccount(serverUrl: String, email: String, password: String): AccountSession =
        json.decodeFromString(accountRequest(serverUrl, "/api/v1/accounts/login", buildJsonObject {
            put("email", email.trim().lowercase())
            put("password", password)
        }.toString()))

    /** The server deliberately returns the same 202 response for valid and invalid invitations. */
    suspend fun requestRegistrationCode(serverUrl: String, inviteCode: String, email: String) {
        accountRequest(serverUrl, "/api/v1/accounts/registration-codes", buildJsonObject {
            put("invite_code", inviteCode.trim())
            put("email", email.trim().lowercase())
        }.toString(), expectedStatus = 202)
    }

    suspend fun registerAccount(
        serverUrl: String, inviteCode: String, email: String, password: String,
        verificationCode: String, displayName: String? = null,
    ): AccountSession = json.decodeFromString(accountRequest(serverUrl, "/api/v1/accounts/register", buildJsonObject {
        put("invite_code", inviteCode.trim())
        put("email", email.trim().lowercase())
        put("password", password)
        put("verification_code", verificationCode)
        displayName?.let { put("display_name", it) }
    }.toString()))

    suspend fun getAccountProfile(): AccountProfile =
        json.decodeFromString<AccountProfileResponse>(request("/api/v1/accounts/profile")).profile
            ?.also(settings::cacheAccountProfile) ?: AccountProfile()

    suspend fun updateAccountProfile(profile: AccountProfile): AccountProfile =
        json.decodeFromString<AccountProfileResponse>(request(
            "/api/v1/accounts/profile",
            method = "PUT",
            body = json.encodeToString(profile),
        )).profile?.also(settings::cacheAccountProfile) ?: AccountProfile()

    suspend fun accountPhonePairingCode(serverUrl: String, sessionToken: String): String =
        json.decodeFromString<AccountPairingCode>(accountRequest(
            serverUrl, "/api/v1/accounts/pairing-codes",
            """{"role":"phone","ttl_seconds":600}""", sessionToken,
        )).code

    suspend fun logoutAccount(serverUrl: String, sessionToken: String) {
        accountRequest(serverUrl, "/api/v1/accounts/logout", "{}", sessionToken)
    }

    suspend fun listAccountInvites(): AccountInviteList =
        json.decodeFromString(request("/api/v1/accounts/invites"))

    suspend fun createAccountInvite(): AccountInviteCreated =
        json.decodeFromString(request("/api/v1/accounts/invites", method = "POST"))

    suspend fun revokeAccountInvite(inviteId: String) {
        request("/api/v1/accounts/invites/${encodePathSegment(inviteId)}", method = "DELETE")
    }

    suspend fun latestBriefing(): DailyBriefing? =
        json.decodeFromString<BriefingResponse>(request("/api/v1/briefings/latest")).briefing

    suspend fun listBriefings(limit: Int = 14): List<BriefingSummary> =
        json.decodeFromString<BriefingListResponse>(
            request("/api/v1/briefings?limit=${limit.coerceIn(1, 30)}"),
        ).briefings

    suspend fun briefingByDate(date: String): DailyBriefing? =
        json.decodeFromString<BriefingResponse>(
            request("/api/v1/briefings/${encodePathSegment(date)}"),
        ).briefing

    private suspend fun accountRequest(
        serverUrl: String, path: String, body: String, sessionToken: String? = null,
        expectedStatus: Int? = null,
    ): String {
        val url = NetworkPolicy.requestServerUrl(SettingsStore.normalizeUrl(serverUrl))
        NetworkPolicy.validate(url)?.let { throw ApiException(it) }
        val builder = Request.Builder().url(url + path).post(body.toRequestBody(jsonMedia))
        sessionToken?.let { builder.header("Authorization", "Bearer $it") }
        return try {
            withResponse(builder.build(), authenticated = false, http = accountClient) {
                if (expectedStatus != null && it.code != expectedStatus) {
                    throw ApiException("服务器返回了意外响应，请稍后再试", it.code)
                }
                it.body?.string().orEmpty()
            }
        } catch (e: ApiException) {
            val message = when (e.statusCode) {
                404 -> "服务器暂未开放账号入口，请联系管理员"
                422 -> "请核对用户名、密码和邀请信息的格式"
                429 -> "尝试过于频繁，请稍后再试"
                503 -> if (path == "/api/v1/accounts/registration-codes" || path == "/api/v1/accounts/register") {
                    "注册邮件服务尚未就绪，请稍后再试"
                } else "服务繁忙，请稍后再试"
                else -> e.message ?: "账号连接失败"
            }
            throw ApiException(message, e.statusCode)
        }
    }

    suspend fun me(): MeResponse = json.decodeFromString(request("/api/v1/me"))

    /** A single sync round keeps its original owner, address and device token. */
    fun personalSyncTransport(): PersonalSyncTransport = capturePersonalSyncTransport(settings)

    fun semesterPublicationTransport(): SemesterPublicationTransport =
        CapturedSemesterPublicationTransport(capturePersonalSyncTransport(settings))

    suspend fun listNotes(
        query: String = "",
        contentType: String = "",
        limit: Int = 50,
        offset: Int = 0,
    ): NotesPage {
        val params = buildString {
            append("?limit=").append(limit)
            append("&offset=").append(offset)
            if (query.isNotBlank()) {
                append("&q=").append(URLEncoder.encode(query, "UTF-8"))
            }
            if (contentType.isNotBlank()) {
                append("&content_type=").append(contentType)
            }
        }
        return json.decodeFromString(request("/api/v1/notes$params"))
    }

    suspend fun noteDetail(jobId: String): NoteDetail =
        json.decodeFromString(request("/api/v1/notes/$jobId"))

    suspend fun listChatSources(): List<ChatSourceItem> =
        json.decodeFromString<ChatSourceList>(request("/api/v1/chat/sources")).items

    suspend fun createChatSource(payload: ChatSourceCreate): ChatSourceItem =
        json.decodeFromString(
            request(
                "/api/v1/chat/sources",
                method = "POST",
                body = json.encodeToString(payload),
            )
        )

    suspend fun uploadChatBatch(payload: ChatBatchRequest): ChatBatchResponse =
        json.decodeFromString(
            request(
                "/api/v1/chat/batches",
                method = "POST",
                body = json.encodeToString(payload),
            )
        )

    suspend fun chatBatchStatus(batchId: String): ChatBatchStatus =
        json.decodeFromString(request("/api/v1/chat/batches/$batchId"))

    suspend fun purgeChatData(): JsonObject =
        json.decodeFromString(
            request(
                "/api/v1/chat/purge",
                method = "POST",
                body = """{"confirm":true}""",
            )
        )

    suspend fun todoNotifications(since: Long, wait: Int = 25): TodoNotificationResponse =
        json.decodeFromString(
            request("/api/v1/todos/notifications?since=$since&wait=$wait")
        )

    suspend fun listTodos(
        scope: String = "all",
        since: String? = null,
        limit: Int = 200,
        cursor: String? = null,
    ): TodoPage {
        val params = buildString {
            append("?scope=").append(URLEncoder.encode(scope, "UTF-8"))
            append("&limit=").append(limit)
            if (!since.isNullOrBlank()) {
                append("&since=").append(URLEncoder.encode(since, "UTF-8"))
            }
            if (!cursor.isNullOrBlank()) {
                append("&cursor=").append(URLEncoder.encode(cursor, "UTF-8"))
            }
        }
        return json.decodeFromString(request("/api/v1/todos$params"))
    }

    suspend fun createTodo(body: JsonObject): TodoItem =
        json.decodeFromString(
            request("/api/v1/todos", method = "POST", body = body.toString())
        )

    suspend fun updateTodo(id: String, body: JsonObject): TodoItem =
        json.decodeFromString(
            request("/api/v1/todos/$id", method = "PATCH", body = body.toString())
        )

    suspend fun completeTodo(id: String): TodoItem =
        json.decodeFromString(
            request("/api/v1/todos/$id/complete", method = "POST")
        )

    suspend fun reopenTodo(id: String): TodoItem =
        json.decodeFromString(
            request("/api/v1/todos/$id/reopen", method = "POST")
        )

    suspend fun dismissTodo(id: String): TodoItem =
        json.decodeFromString(
            request("/api/v1/todos/$id/dismiss", method = "POST")
        )

    suspend fun deleteTodo(id: String) {
        request("/api/v1/todos/$id", method = "DELETE")
    }

    suspend fun deleteAllTodos() {
        request("/api/v1/todos?all=true", method = "DELETE")
    }

    suspend fun reportDeviceHealth(payload: DeviceHealthReport): JsonObject =
        json.decodeFromString(
            request(
                "/api/v1/devices/health",
                method = "POST",
                body = json.encodeToString(payload),
            )
        )

    suspend fun deviceHealth(): DeviceHealthList =
        json.decodeFromString(request("/api/v1/devices/health"))

    suspend fun downloadNoteFile(jobId: String, name: String): ByteArray {
        val request = authorizedRequest("/api/v1/notes/$jobId/files/$name", "GET")
        return withResponse(request) { it.body?.bytes() ?: ByteArray(0) }
    }

    suspend fun createRecording(payload: RecordingCreateRequest): RecordingCreateResponse {
        val body = json.encodeToString(payload)
        return json.decodeFromString(
            request("/api/v1/recordings", method = "POST", body = body)
        )
    }

    suspend fun recordingChunks(recordingId: String): ChunkStatusResponse =
        json.decodeFromString(request("/api/v1/recordings/$recordingId/chunks"))

    suspend fun uploadChunk(
        recordingId: String,
        index: Int,
        data: ByteArray,
        sha256: String,
    ) {
        val request = Request.Builder()
            .url("${baseUrl()}/api/v1/recordings/$recordingId/chunks/$index")
            .header("Authorization", "Bearer ${settings.token}")
            .header("X-Chunk-SHA256", sha256)
            .put(data.toRequestBody(binaryMedia))
            .build()
        withResponse(request, authenticated = true, http = uploadClient) { }
    }

    fun resetConnections() {
        client.connectionPool.evictAll()
        uploadClient.connectionPool.evictAll()
    }

    suspend fun completeRecording(recordingId: String): CompleteResponse {
        val body = request("/api/v1/recordings/$recordingId/complete", method = "POST")
        return json.decodeFromString(body)
    }

    /** Ask the server to apply an automatic timetable-based title to an untitled recording. */
    suspend fun updateRecordingAutoTitle(recordingId: String, title: String): RecordingAutoTitleResponse =
        json.decodeFromString(
            request(
                "/api/v1/recordings/${encodePathSegment(recordingId)}/auto-title",
                method = "PATCH",
                body = json.encodeToString(RecordingAutoTitleRequest(title)),
            )
        )

    suspend fun processingStatus(recordingId: String): ProcessingStatus =
        json.decodeFromString(processingRequest(recordingId))

    suspend fun backfillRecordingTasks(recordingId: String): RecordingTaskBackfillResult =
        json.decodeFromString(request(
            "/api/v1/recordings/${encodePathSegment(recordingId)}/tasks/backfill",
            method = "POST",
        ))

    suspend fun cancelProcessing(recordingId: String) {
        processingRequest(recordingId, "cancel")
    }

    suspend fun retryProcessing(recordingId: String) {
        processingRequest(recordingId, "retry")
    }

    private suspend fun processingRequest(recordingId: String, action: String? = null): String {
        val suffix = action?.let { "/$it" }.orEmpty()
        val request = authorizedRequest(
            "/api/v1/recordings/$recordingId/processing$suffix",
            if (action == null) "GET" else "POST",
        )
        return withResponse(request, authenticated = true, http = processingClient) {
            it.body?.string().orEmpty()
        }
    }

    suspend fun latestApp(): AppRelease? {
        val request = Request.Builder()
            .url("${baseUrl()}/api/v1/app/latest")
            .get()
            .build()
        return try {
            json.decodeFromString(execute(request, authenticated = false))
        } catch (e: ApiException) {
            if (e.statusCode == 404) null else throw e
        }
    }

    suspend fun downloadApk(
        apkPath: String,
        target: File,
        expectedSha256: String,
        expectedSize: Long,
        onProgress: (Float) -> Unit,
    ): File = withContext(Dispatchers.IO) {
        val path = apkPath.trim()
        if (!path.startsWith("/")) throw ApiException("更新地址无效", 400)
        val request = Request.Builder().url(baseUrl() + path).get().build()
        val response = try {
            downloadClient.newCall(request).await()
        } catch (e: IOException) {
            throw ApiException("下载更新失败：${e.message ?: "网络错误"}")
        }
        if (!response.isSuccessful) {
            val text = runCatching { response.body?.string().orEmpty() }.getOrDefault("")
            response.close()
            throw ApiException(parseError(text, response.code), response.code)
        }
        val parent = target.parentFile ?: throw ApiException("无法创建更新缓存目录")
        parent.mkdirs()
        val temp = File(parent, target.name + ".part")
        try {
            response.use { resp ->
                val body = resp.body ?: throw ApiException("服务器未返回安装包")
                val total = body.contentLength().takeIf { it > 0 } ?: expectedSize
                body.byteStream().use { input ->
                    temp.outputStream().use { output ->
                        val buffer = ByteArray(256 * 1024)
                        var copied = 0L
                        while (true) {
                            val read = input.read(buffer)
                            if (read < 0) break
                            output.write(buffer, 0, read)
                            copied += read
                            if (total > 0) {
                                onProgress((copied.toFloat() / total).coerceIn(0f, 1f))
                            }
                        }
                    }
                }
            }
            if (expectedSize > 0 && temp.length() != expectedSize) {
                throw ApiException("安装包大小校验失败，请重新下载")
            }
            if (!sha256(temp).equals(expectedSha256.trim(), ignoreCase = true)) {
                throw ApiException("安装包校验失败，请重新下载")
            }
            if (target.exists() && !target.delete()) {
                throw ApiException("无法替换旧的安装包")
            }
            if (!temp.renameTo(target)) {
                temp.copyTo(target, overwrite = true)
                temp.delete()
            }
            onProgress(1f)
            target
        } catch (e: Exception) {
            temp.delete()
            throw e
        }
    }

    private fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                digest.update(buffer, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private fun baseUrl(): String {
        if (!settings.isPaired) throw ApiException("尚未配对", 401)
        val url = NetworkPolicy.requestServerUrl(settings.serverUrl)
        NetworkPolicy.validate(url)?.let { throw ApiException(it, 400) }
        return url
    }

    private fun authorizedRequest(path: String, method: String): Request {
        if (!settings.isPaired) throw ApiException("尚未配对", 401)
        val builder = Request.Builder()
            .url(baseUrl() + path)
            .header("Authorization", "Bearer ${settings.token}")
        when (method) {
            "GET" -> builder.get()
            else -> builder.method(method, ByteArray(0).toRequestBody(null))
        }
        return builder.build()
    }

    private suspend fun request(
        path: String,
        method: String = "GET",
        body: String? = null,
    ): String {
        if (!settings.isPaired) throw ApiException("尚未配对", 401)
        val builder = Request.Builder()
            .url(baseUrl() + path)
            .header("Authorization", "Bearer ${settings.token}")
        when {
            body != null -> builder.method(method, body.toRequestBody(jsonMedia))
            method == "GET" -> builder.get()
            else -> builder.method(method, ByteArray(0).toRequestBody(null))
        }
        return execute(builder.build(), authenticated = true)
    }

    private suspend fun execute(request: Request, authenticated: Boolean): String =
        withResponse(request, authenticated) { response ->
            response.body?.string().orEmpty()
        }

    /** Consume and close before resuming the caller, including callers on the UI thread. */
    private suspend fun <T> withResponse(
        request: Request,
        authenticated: Boolean = true,
        http: OkHttpClient = client,
        consume: (Response) -> T,
    ): T = withContext(Dispatchers.IO) {
        val finalRequest = if (authenticated && request.header("Authorization") == null) {
            request.newBuilder().header("Authorization", "Bearer ${settings.token}").build()
        } else {
            request
        }
        try {
            http.newCall(finalRequest).await().use { response ->
                if (!response.isSuccessful) {
                    if (authenticated && response.code == 401) {
                        finalRequest.header("Authorization")?.takeIf { it.startsWith("Bearer ") }
                            ?.removePrefix("Bearer ")?.let(settings::invalidateAuthentication)
                    }
                    val text = runCatching { response.body?.string().orEmpty() }.getOrDefault("")
                    throw ApiException(parseError(text, response.code), response.code)
                }
                consume(response)
            }
        } catch (e: ApiException) {
            throw e
        } catch (e: IOException) {
            throw ApiException(NetworkPolicy.connectionError(e))
        }
    }

    private fun parseError(body: String, code: Int): String {
        val detail = runCatching {
            json.parseToJsonElement(body).jsonObject["detail"]
        }.getOrNull()
        return when (detail) {
            is JsonPrimitive -> detail.content
            null -> "服务器返回 $code"
            // Validation responses can contain the rejected input, including passwords.
            else -> "请求格式不正确，请核对输入字段"
        }
    }

    private suspend fun Call.await(): Response = suspendCancellableCoroutine { cont ->
        enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                if (cont.isActive) cont.resumeWithException(e)
            }

            override fun onResponse(call: Call, response: Response) {
                if (cont.isActive) cont.resume(response) else response.close()
            }
        })
        cont.invokeOnCancellation { runCatching { cancel() } }
    }
}
