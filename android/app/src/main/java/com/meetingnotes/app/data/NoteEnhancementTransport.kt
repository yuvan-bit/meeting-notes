package com.meetingnotes.app.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.util.concurrent.TimeUnit

/** Captures one owner/device session and never follows a credential redirect. */
class NoteEnhancementTransport internal constructor(private val settings: SettingsStore, httpClient: OkHttpClient) {
    constructor(settings: SettingsStore) : this(settings, OkHttpClient())

    private val guard = capturePersonalSyncTransport(settings)
    private val captured = guard.withCurrentSession { Pair(NetworkPolicy.requestServerUrl(SettingsStore.normalizeUrl(settings.serverUrl)).toHttpUrl(), settings.token) }
    private val base = captured.first
    private val credential = captured.second
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val media = "application/json; charset=utf-8".toMediaType()
    private val client = httpClient.newBuilder().followRedirects(false).followSslRedirects(false)
        .retryOnConnectionFailure(false).connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(65, TimeUnit.SECONDS).writeTimeout(60, TimeUnit.SECONDS)
        .callTimeout(90, TimeUnit.SECONDS).addNetworkInterceptor { chain ->
            guard.requireCurrentSession()
            val request = chain.request()
            if (request.url.host != base.host || request.url.scheme != base.scheme || request.url.port != base.port ||
                request.header("Authorization") != "Bearer $credential") throw IOException("笔记连接已变化")
            chain.proceed(request)
        }.build()

    init { NetworkPolicy.validate(base.toString())?.let { throw IOException(it) }; guard.requireCurrentSession() }

    fun <T> withCurrentSession(block: () -> T): T = guard.withCurrentSession(block)

    private suspend fun request(method: String, segments: List<String>, body: ByteArray? = null,
                                query: Map<String, String> = emptyMap(), uploadId: String? = null): ByteArray = withContext(Dispatchers.IO) {
        guard.requireCurrentSession()
        val url = base.newBuilder().addPathSegments("api/v1").apply {
            segments.forEach { addPathSegment(it) }
            query.forEach { (key, value) -> addQueryParameter(key, value) }
        }.build()
        val builder = Request.Builder().url(url).header("Authorization", "Bearer $credential")
        uploadId?.let { builder.header("X-Upload-Id", it) }
        when (method) {
            "GET" -> builder.get()
            "DELETE" -> builder.delete()
            else -> builder.method(method, (body ?: ByteArray(0)).toRequestBody(if (uploadId == null) media else "application/octet-stream".toMediaType()))
        }
        try {
            client.newCall(builder.build()).execute().use { response ->
                guard.requireCurrentSession()
                if (response.code == 401) {
                    guard.withCurrentSession { settings.invalidateAuthentication(credential) }
                    throw NoteEnhancementException(401)
                }
                if (!response.isSuccessful) throw NoteEnhancementException(response.code)
                val responseBody = response.body ?: throw NoteEnhancementException(502)
                val maximum = if (segments.firstOrNull() == "images") 10L * 1024 * 1024 else 4L * 1024 * 1024
                if (responseBody.contentLength() > maximum || responseBody.source().request(maximum + 1)) throw NoteEnhancementException(502)
                responseBody.bytes().also { guard.requireCurrentSession() }
            }
        } catch (e: NoteEnhancementException) { throw e }
        catch (_: IOException) { guard.requireCurrentSession(); throw NoteEnhancementException() }
    }

    suspend fun load(jobId: String): NoteEnhancements = json.decodeFromString(request("GET", listOf("notes", jobId, "enhancements")).decodeToString())

    suspend fun generate(jobId: String, revision: String) {
        request("POST", listOf("notes", jobId, "highlights", "generate"), buildJsonObject { put("revision", revision) }.toString().toByteArray())
    }

    suspend fun refreshHighlights(jobId: String, revision: String) {
        val raw = request(
            "POST",
            listOf("notes", jobId, "highlights", "generate"),
            buildJsonObject { put("revision", revision) }.toString().toByteArray(),
            query = mapOf("refresh" to "true"),
        ).decodeToString()
        val state = runCatching {
            json.parseToJsonElement(raw).jsonObject["state"]?.jsonPrimitive?.contentOrNull
        }.getOrNull()
        if (state != "succeeded") throw IOException("识别结果尚不确定，原有知识点已保留，请稍后再试")
    }

    suspend fun add(jobId: String, revision: String, raw: String, startUtf16: Int, endUtf16: Int): NoteHighlight =
        json.decodeFromString(request("POST", listOf("notes", jobId, "highlights"), buildJsonObject {
            put("revision", revision); put("start", noteCodePointOffset(raw, startUtf16));
            put("end", noteCodePointOffset(raw, endUtf16)); put("quote", raw.substring(startUtf16, endUtf16))
        }.toString().toByteArray()).decodeToString())

    suspend fun deleteHighlight(jobId: String, id: String) { request("DELETE", listOf("notes", jobId, "highlights", id)) }

    suspend fun ask(jobId: String, draft: NoteLearningDraft): NoteQuestionResult = json.decodeFromString(request(
        "POST", listOf("notes", jobId, "highlights", draft.highlightId, "question"), buildJsonObject {
            put("revision", draft.revision); put("question", draft.question); put("request_id", draft.requestId)
        }.toString().toByteArray()).decodeToString())

    /** Read a single server SSE response. Calls are never retried because the server may already have charged the request. */
    suspend fun askStreaming(
        jobId: String,
        draft: NoteLearningDraft,
        onDelta: suspend (String) -> Unit,
    ): NoteQuestionResult = withContext(Dispatchers.IO) {
        guard.requireCurrentSession()
        val url = base.newBuilder().addPathSegments("api/v1")
            .addPathSegment("notes").addPathSegment(jobId)
            .addPathSegment("highlights").addPathSegment(draft.highlightId)
            .addPathSegment("question").addPathSegment("stream")
            .build()
        val payload = buildJsonObject {
            put("revision", draft.revision)
            put("question", draft.question)
            put("request_id", draft.requestId)
        }.toString().toRequestBody(media)
        val call = client.newCall(Request.Builder().url(url)
            .header("Authorization", "Bearer $credential")
            .header("Accept", "text/event-stream")
            .post(payload).build())
        val ownerJob = currentCoroutineContext()[Job]
        val cancellation = ownerJob?.invokeOnCompletion { if (ownerJob.isCancelled) call.cancel() }
        try {
            call.execute().use { response ->
                guard.requireCurrentSession()
                if (response.code == 401) {
                    guard.withCurrentSession { settings.invalidateAuthentication(credential) }
                    throw NoteEnhancementException(401)
                }
                if (!response.isSuccessful) throw NoteEnhancementException(response.code)
                val responseBody = response.body ?: throw NoteEnhancementException(502)
                val responseType = responseBody.contentType()
                if (responseType == null || !responseType.type.equals("text", ignoreCase = true) ||
                    !responseType.subtype.equals("event-stream", ignoreCase = true)) throw NoteEnhancementException(502)

                val source = responseBody.source()
                val dataLines = mutableListOf<String>()
                var eventName = ""
                var totalBytes = 0
                val streamed = StringBuilder()
                var result: NoteQuestionResult? = null

                suspend fun dispatchEvent() {
                    if (eventName.isBlank() && dataLines.isEmpty()) return
                    val kind = eventName
                    val data = dataLines.joinToString("\n")
                    eventName = ""
                    dataLines.clear()
                    if (kind.isBlank() || data.isBlank()) throw NoteEnhancementException(502)
                    val value = try { json.parseToJsonElement(data).jsonObject }
                    catch (_: Exception) { throw NoteEnhancementException(502) }
                    when (kind) {
                        "token" -> {
                            if (result != null) throw NoteEnhancementException(502)
                            val delta = value["text"]?.jsonPrimitive?.contentOrNull
                                ?: throw NoteEnhancementException(502)
                            if (delta.isNotEmpty()) {
                                val answerCodePoints = streamed.codePointCount(0, streamed.length) +
                                    delta.codePointCount(0, delta.length)
                                if (answerCodePoints > 6000) throw NoteEnhancementException(502)
                                streamed.append(delta)
                                guard.requireCurrentSession()
                                onDelta(delta)
                                guard.requireCurrentSession()
                            }
                        }
                        "done" -> {
                            if (result != null) throw NoteEnhancementException(502)
                            val payload = value["result"] ?: throw NoteEnhancementException(502)
                            val final = try { json.decodeFromJsonElement<NoteQuestionResult>(payload) }
                            catch (_: Exception) { throw NoteEnhancementException(502) }
                            if (final.state == "succeeded" && final.answer != streamed.toString())
                                throw NoteEnhancementException(502)
                            result = final
                        }
                        else -> throw NoteEnhancementException(502)
                    }
                }

                while (!source.exhausted()) {
                    guard.requireCurrentSession()
                    val line = source.readUtf8Line() ?: break
                    totalBytes += line.toByteArray(Charsets.UTF_8).size + 1
                    if (totalBytes > 256 * 1024 || line.length > 128 * 1024) throw NoteEnhancementException(502)
                    if (line.isEmpty()) {
                        dispatchEvent()
                    } else if (!line.startsWith(':')) {
                        val separator = line.indexOf(':')
                        val field = if (separator < 0) line else line.substring(0, separator)
                        var content = if (separator < 0) "" else line.substring(separator + 1)
                        if (content.startsWith(' ')) content = content.substring(1)
                        when (field) {
                            "event" -> eventName = content
                            "data" -> dataLines += content
                        }
                    }
                }
                if (eventName.isNotBlank() || dataLines.isNotEmpty()) dispatchEvent()
                guard.requireCurrentSession()
                result ?: throw NoteEnhancementException(502)
            }
        } catch (e: NoteEnhancementException) {
            throw e
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (_: IOException) {
            guard.requireCurrentSession()
            throw NoteEnhancementException()
        } finally {
            cancellation?.dispose()
            call.cancel()
        }
    }

    suspend fun loadQuestionHistory(jobId: String, highlightId: String, limit: Int = 20, cursor: String? = null): NoteQuestionHistoryPage {
        require(limit in 1..50) { "问题记录页大小无效" }
        require(cursor == null || cursor.length in 4..80) { "问题记录游标无效" }
        val query = buildMap {
            put("limit", limit.toString())
            cursor?.takeIf { it.isNotBlank() }?.let { put("cursor", it) }
        }
        val page = json.decodeFromString<NoteQuestionHistoryPage>(request(
            "GET", listOf("notes", jobId, "highlights", highlightId, "questions"), query = query
        ).decodeToString())
        if (page.hasMore && page.nextCursor.isNullOrBlank()) throw NoteEnhancementException(502)
        return page
    }

    suspend fun photo(jobId: String, bytes: ByteArray, uploadId: String) {
        require(bytes.size <= 8 * 1024 * 1024) { "图片超过 8 MiB" }
        request("POST", listOf("notes", jobId, "photos"), bytes, uploadId = uploadId)
    }

    suspend fun deletePhoto(jobId: String, photoId: String) { request("DELETE", listOf("notes", jobId, "photos", photoId)) }

    suspend fun image(imageId: String, thumbnail: Boolean = true): ByteArray =
        request("GET", listOf("images", imageId), query = mapOf("thumbnail" to thumbnail.toString()))
}

class NoteEnhancementException(val status: Int = 0) : IOException(when (status) {
    401 -> "连接已失效，请重新登录；本机提问和照片保留"
    403, 404 -> "当前笔记或知识点不可用，请刷新"
    409 -> "笔记或知识点已变化，请刷新并重新定位；原提问保留"
    413 -> "内容或图片过大，请缩小后重试"
    422 -> "请检查图片格式或围绕所选知识点提问"
    429 -> "请求较频繁，请稍后再试"
    503 -> "知识点 AI 尚未配置，选区和提问已保留"
    else -> "笔记连接未完成，内容已保留，可稍后重试"
})
