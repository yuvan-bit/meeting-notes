package com.meetingnotes.app.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.MediaType.Companion.toMediaType
import java.util.concurrent.TimeUnit

/** Short, origin-bound image requests. A pending result never changes another login's cache. */
class AccountProfileTransport internal constructor(private val settings: SettingsStore, httpClient: OkHttpClient) {
    constructor(settings: SettingsStore) : this(settings, OkHttpClient())

    private val json = Json { ignoreUnknownKeys = true }
    private val client = httpClient.newBuilder().followRedirects(false).followSslRedirects(false)
        .retryOnConnectionFailure(false).connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS).writeTimeout(30, TimeUnit.SECONDS)
        .callTimeout(45, TimeUnit.SECONDS).build()

    suspend fun uploadAvatar(raw: ByteArray): AccountProfile {
        require(raw.isNotEmpty() && raw.size <= MAX_IMAGE_BYTES) { "请选择 8 MiB 以内的图片" }
        return profileRequest("PUT", raw)
    }

    suspend fun removeAvatar(): AccountProfile = profileRequest("DELETE", null)

    private suspend fun profileRequest(method: String, raw: ByteArray?): AccountProfile {
        val bytes = exchange("/api/v1/accounts/profile/avatar", method, raw)
        return json.decodeFromString<AccountProfileResponse>(bytes.toString(Charsets.UTF_8)).profile
            ?: throw ApiException("服务器未返回个人资料")
    }

    suspend fun image(imageId: String): ByteArray {
        require(imageId.matches(Regex("[A-Za-z0-9_-]{1,100}"))) { "头像引用无效" }
        return exchange("/api/v1/images/$imageId?thumbnail=true", "GET", null)
    }

    private suspend fun exchange(path: String, method: String, raw: ByteArray?): ByteArray = withContext(Dispatchers.IO) {
        val guard = capturePersonalSyncTransport(settings)
        val captured = guard.withCurrentSession {
            Pair(NetworkPolicy.requestServerUrl(settings.serverUrl), settings.token)
        }
        NetworkPolicy.validate(captured.first)?.let { throw ApiException(it) }
        val builder = Request.Builder().url(captured.first + path)
            .header("Authorization", "Bearer ${captured.second}")
        when (method) {
            "PUT" -> builder.put(requireNotNull(raw).toRequestBody("application/octet-stream".toMediaType()))
            "DELETE" -> builder.delete()
            else -> builder.get()
        }
        guard.requireCurrentSession()
        client.newCall(builder.build()).execute().use { response ->
            guard.requireCurrentSession()
            if (response.code == 401) {
                guard.withCurrentSession { settings.invalidateAuthentication(captured.second) }
                throw ApiException("登录状态已失效，请重新登录", 401)
            }
            if (!response.isSuccessful) {
                val text = response.body?.string().orEmpty().take(4000)
                val detail = runCatching { json.parseToJsonElement(text).jsonObject["detail"]?.jsonPrimitive?.content }.getOrNull()
                throw ApiException(detail?.take(200) ?: "头像请求失败，请稍后重试", response.code)
            }
            val body = response.body ?: throw ApiException("服务器未返回图片资料")
            if (body.contentLength() > MAX_IMAGE_BYTES) throw ApiException("图片响应过大")
            body.byteStream().use { stream ->
                val result = java.io.ByteArrayOutputStream()
                val buffer = ByteArray(32 * 1024)
                while (true) {
                    val read = stream.read(buffer)
                    if (read < 0) break
                    if (result.size() + read > MAX_IMAGE_BYTES) throw ApiException("图片响应过大")
                    result.write(buffer, 0, read)
                }
                result.toByteArray().also { guard.requireCurrentSession() }
            }
        }
    }

    companion object { const val MAX_IMAGE_BYTES = 8 * 1024 * 1024 }
}
