package com.meetingnotes.app.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.concurrent.TimeUnit

@Serializable
data class ArchiveReference(
    val kind: String, @SerialName("entity_id") val entityId: String,
    val title: String? = null, val available: Boolean = true,
)

@Serializable
data class PersonalArchive(
    val id: String, val title: String, val description: String = "", val revision: Long,
    val references: List<ArchiveReference> = emptyList(),
    @SerialName("created_at") val createdAt: String = "",
    @SerialName("updated_at") val updatedAt: String = "",
)

@Serializable
data class OrganizationLesson(
    @SerialName("semester_id") val semesterId: String,
    @SerialName("lesson_id") val lessonId: String,
    val title: String, val date: String,
    @SerialName("course_id") val courseId: String = "",
    @SerialName("semester_revision") val semesterRevision: Long = 0,
)

@Serializable
data class RecordingClassification(
    @SerialName("recording_id") val recordingId: String, val revision: Long = 0,
    val kind: String = "unclassified", val locked: Boolean = false,
    val courses: List<OrganizationLesson> = emptyList(),
    val evidence: JsonObject = JsonObject(emptyMap()),
    @SerialName("updated_at") val updatedAt: String? = null,
)

@Serializable private data class ArchiveList(val items: List<PersonalArchive> = emptyList())
@Serializable private data class OrganizationResourceList(val items: List<ArchiveReference> = emptyList())
@Serializable private data class OrganizationLessonList(val items: List<OrganizationLesson> = emptyList())

/** Owner-captured CAS writes. Transient failures keep the original draft and revision. */
class OrganizationTransport internal constructor(private val settings: SettingsStore, httpClient: OkHttpClient) {
    constructor(settings: SettingsStore) : this(settings, OkHttpClient())

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val client = httpClient.newBuilder().followRedirects(false).followSslRedirects(false)
        .retryOnConnectionFailure(false).connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(25, TimeUnit.SECONDS).callTimeout(35, TimeUnit.SECONDS).build()

    suspend fun archives(): List<PersonalArchive> {
        val items = mutableListOf<PersonalArchive>()
        var offset = 0
        while (true) {
            val page = json.decodeFromString<ArchiveList>(request("/archives?limit=200&offset=$offset")).items
            items.addAll(page)
            if (page.size < 200) break
            require(items.size <= 10000) { "档案数量过多，请联系管理员" }
            offset += page.size
        }
        return items.distinctBy { it.id }
    }

    suspend fun archive(id: String): PersonalArchive = json.decodeFromString(request("/archives/${pathId(id)}"))

    suspend fun createArchive(id: String, title: String, description: String): PersonalArchive =
        json.decodeFromString(request("/archives", "POST", buildJsonObject { put("id", id); put("title", title); put("description", description) }))

    suspend fun editArchive(archive: PersonalArchive, title: String, description: String): PersonalArchive =
        json.decodeFromString(request("/archives/${pathId(archive.id)}", "PUT", buildJsonObject { put("expected_revision", archive.revision); put("title", title); put("description", description) }))

    suspend fun deleteArchive(archive: PersonalArchive) {
        request("/archives/${pathId(archive.id)}?expected_revision=${archive.revision}", "DELETE")
    }

    suspend fun resources(): List<ArchiveReference> =
        json.decodeFromString<OrganizationResourceList>(request("/organization/resources")).items

    suspend fun lessons(): List<OrganizationLesson> = json.decodeFromString<OrganizationLessonList>(request("/organization/lessons")).items

    suspend fun addReference(archive: PersonalArchive, reference: ArchiveReference): PersonalArchive =
        json.decodeFromString(request("/archives/${pathId(archive.id)}/references", "PUT", buildJsonObject {
            put("expected_revision", archive.revision); put("kind", reference.kind); put("entity_id", reference.entityId)
        }))

    suspend fun removeReference(archive: PersonalArchive, reference: ArchiveReference): PersonalArchive =
        json.decodeFromString(request("/archives/${pathId(archive.id)}/references/${pathId(reference.kind)}/${pathId(reference.entityId)}?expected_revision=${archive.revision}", "DELETE"))

    suspend fun classification(recordingId: String): RecordingClassification =
        json.decodeFromString(request("/recordings/${pathId(recordingId)}/classification"))

    suspend fun classify(current: RecordingClassification, kind: String, locked: Boolean, lessons: List<OrganizationLesson>): RecordingClassification =
        json.decodeFromString(request("/recordings/${pathId(current.recordingId)}/classification", "PUT", buildJsonObject {
            put("expected_revision", current.revision); put("kind", kind); put("locked", locked)
            put("courses", buildJsonArray { lessons.forEach { lesson -> add(buildJsonObject { put("semester_id", lesson.semesterId); put("lesson_id", lesson.lessonId) }) } })
        }))

    private suspend fun request(path: String, method: String = "GET", body: JsonObject? = null): String = withContext(Dispatchers.IO) {
        val guard = capturePersonalSyncTransport(settings)
        val captured = guard.withCurrentSession {
            Pair(NetworkPolicy.requestServerUrl(settings.serverUrl), settings.token)
        }
        NetworkPolicy.validate(captured.first)?.let { throw ApiException(it) }
        val builder = Request.Builder().url(captured.first + "/api/v1" + path).header("Authorization", "Bearer ${captured.second}")
        when (method) {
            "POST", "PUT" -> builder.method(method, (body?.toString() ?: "{}").toRequestBody("application/json; charset=utf-8".toMediaType()))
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
            val stream = response.body?.byteStream() ?: throw ApiException("服务未返回资料")
            val bytes = stream.use { input ->
                val out = java.io.ByteArrayOutputStream()
                val buffer = ByteArray(32 * 1024)
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    if (out.size() + count > 12 * 1024 * 1024) throw ApiException("资料响应过大，请减少单份档案内容")
                    out.write(buffer, 0, count)
                }
                out.toByteArray()
            }
            guard.requireCurrentSession()
            val text = bytes.toString(Charsets.UTF_8)
            if (!response.isSuccessful) {
                val message = when (response.code) {
                    404 -> "资料不存在或服务器暂未开放此功能"
                    409 -> "资料已在其他设备更改，请刷新后核对；当前输入仍保留"
                    else -> runCatching { json.parseToJsonElement(text).jsonObject["detail"]?.jsonPrimitive?.content }.getOrNull()?.take(200) ?: "同步失败，请联网后重试"
                }
                throw ApiException(message, response.code)
            }
            text
        }
    }

    private fun pathId(value: String): String {
        require(value.matches(Regex("[A-Za-z0-9][A-Za-z0-9._:-]{0,99}"))) { "资料身份无效" }
        return value
    }
}
