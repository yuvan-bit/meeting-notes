package com.meetingnotes.app.data

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import com.meetingnotes.app.personal.PersonalProfileSyncCodec

const val PERSONAL_SYNC_MAX_REVISION: Long = 9_007_199_254_740_991L
private val personalKinds = setOf("semester", "course", "lesson", "profile", "source_profile")
private val personalId = Regex("[A-Za-z0-9][A-Za-z0-9._:-]{0,99}")

class PersonalSyncValidationException : IllegalArgumentException("个人同步数据格式无效，原资料已保留")

internal fun personalSyncRequire(value: Boolean) {
    if (!value) throw PersonalSyncValidationException()
}

internal fun validatePersonalSyncKey(kind: String, objectId: String) {
    personalSyncRequire(kind in personalKinds && personalId.matches(objectId))
}

internal fun validatePersonalSyncRevision(revision: Long, allowZero: Boolean = true) {
    personalSyncRequire(revision in (if (allowZero) 0L else 1L)..PERSONAL_SYNC_MAX_REVISION)
}

/** The transport rejects extra fields before any confirmed payload leaves the device. */
private fun validatePersonalSyncData(kind: String, objectId: String, data: JsonObject) {
    val fields = when (kind) {
        "semester" -> setOf("title", "monday", "weeks", "timezone", "periods")
        "course" -> setOf("semester_id", "title", "teacher")
        "lesson" -> setOf("semester_id", "course_id", "date", "week", "location", "period_start", "period_end", "timezone", "started_at", "ended_at")
        "profile" -> setOf("names", "class_names", "course_ids", "groups", "roles", "effective_from", "effective_until", "history")
        "source_profile" -> setOf("profile_id", "source_id", "names", "class_names", "course_ids", "groups", "roles", "direct", "everyone", "effective_from", "effective_until")
        else -> throw PersonalSyncValidationException()
    }
    personalSyncRequire(data.keys.all { it in fields })
    if (kind == "profile" && data["history"] != null && data["history"] !is JsonNull) {
        try {
            personalSyncRequire(PersonalProfileSyncCodec.decode(data).profileId == objectId)
        } catch (_: Exception) {
            throw PersonalSyncValidationException()
        }
        return
    }
    val required = when (kind) {
        "semester" -> setOf("title", "monday", "weeks", "timezone")
        "course" -> setOf("semester_id", "title")
        "lesson" -> setOf("semester_id", "course_id", "date", "week")
        "source_profile" -> setOf("profile_id", "source_id")
        else -> emptySet()
    }
    personalSyncRequire(data.keys.containsAll(required))
    // Scalar/list types and time/relationship semantics remain server validated.
    // No arbitrary object may hide authentication material in a nested field.
    data.forEach { (key, value) ->
        if (kind == "semester" && key == "periods") {
            personalSyncRequire(value is JsonArray && value.size <= 30)
            (value as JsonArray).forEach { period ->
                personalSyncRequire(period is JsonObject && period.keys == setOf("start", "end"))
                personalSyncRequire((period as JsonObject).values.none { it is JsonObject || it is JsonArray })
            }
        } else {
            personalSyncRequire(value !is JsonObject)
            if (value is JsonArray) personalSyncRequire(value.none { it is JsonObject || it is JsonArray })
        }
    }
    personalSyncRequire(data.toString().toByteArray(Charsets.UTF_8).size <= 32 * 1024)
}

@Serializable
data class PersonalSyncItem(
    val kind: String,
    @SerialName("object_id") val objectId: String,
    val revision: Long,
    val data: JsonObject? = null,
    @SerialName("created_at") val createdAt: String? = null,
    @SerialName("updated_at") val updatedAt: String? = null,
    @SerialName("deleted_at") val deletedAt: String? = null,
) {
    fun validate(): PersonalSyncItem = apply {
        validatePersonalSyncKey(kind, objectId)
        validatePersonalSyncRevision(revision, allowZero = false)
        personalSyncRequire((deletedAt == null) == (data != null))
        personalSyncRequire(deletedAt == null || deletedAt.isNotBlank())
        data?.let { validatePersonalSyncData(kind, objectId, it) }
    }
}

@Serializable
data class PersonalSyncOperation(
    @SerialName("operation_id") val operationId: String,
    @SerialName("object_id") val objectId: String,
    val kind: String,
    val action: String = "upsert",
    @SerialName("base_revision") val baseRevision: Long,
    val confirmed: Boolean = true,
    val data: JsonObject? = null,
) {
    fun validate(): PersonalSyncOperation = apply {
        validatePersonalSyncKey(kind, objectId)
        personalSyncRequire(personalId.matches(operationId))
        validatePersonalSyncRevision(baseRevision)
        when (action) {
            "delete" -> personalSyncRequire(data == null)
            "upsert", "restore" -> {
                personalSyncRequire(confirmed && data != null)
                validatePersonalSyncData(kind, objectId, data!!)
            }
            else -> throw PersonalSyncValidationException()
        }
    }
}

@Serializable
data class PersonalSyncReceipt(
    val applied: Boolean,
    val item: PersonalSyncItem,
    @SerialName("server_revision") val serverRevision: Long,
) {
    fun validate(): PersonalSyncReceipt = apply {
        personalSyncRequire(applied)
        item.validate()
        validatePersonalSyncRevision(serverRevision, allowZero = false)
        personalSyncRequire(item.revision <= serverRevision)
    }
}

@Serializable
data class PersonalSyncPage(
    val items: List<PersonalSyncItem> = emptyList(),
    @SerialName("server_revision") val serverRevision: Long,
    @SerialName("next_cursor") val nextCursor: String? = null,
    @SerialName("checkpoint_revision") val checkpointRevision: Long? = null,
    @SerialName("kind_scope") val kindScope: String? = null,
) {
    fun validate(since: Long = 0L, expectedScope: String? = null): PersonalSyncPage = apply {
        validatePersonalSyncRevision(since)
        validatePersonalSyncRevision(serverRevision)
        personalSyncRequire(since <= serverRevision && items.size <= 200 && kindScope == expectedScope)
        expectedScope?.let { personalSyncRequire(it in setOf("semester", "course", "lesson", "profile", "source_profile")) }
        var previous = since
        items.forEach { item ->
            item.validate()
            if (expectedScope != null) personalSyncRequire(item.kind == expectedScope)
            personalSyncRequire(item.revision > previous && item.revision <= serverRevision)
            previous = item.revision
        }
        if (nextCursor != null) {
            personalSyncRequire(nextCursor.isNotBlank() && nextCursor.length <= 1024)
            personalSyncRequire(items.isNotEmpty() && previous < serverRevision && checkpointRevision == null)
        } else {
            personalSyncRequire(checkpointRevision == serverRevision)
            if (expectedScope == null) {
                personalSyncRequire(if (items.isEmpty()) since == serverRevision else previous == serverRevision)
            } else {
                // A scoped feed advances over revisions belonging to other object kinds.
                personalSyncRequire(items.isEmpty() || previous <= serverRevision)
            }
        }
    }
}

@Serializable
data class PersonalSyncConflict(
    val error: String,
    val current: PersonalSyncItem? = null,
    @SerialName("server_revision") val serverRevision: Long? = null,
) {
    fun validate(): PersonalSyncConflict = apply {
        personalSyncRequire(Regex("[a-z][a-z0-9_]{0,79}").matches(error))
        current?.validate()
        serverRevision?.let {
            validatePersonalSyncRevision(it)
            personalSyncRequire(current == null || current.revision <= it)
        }
    }
}
