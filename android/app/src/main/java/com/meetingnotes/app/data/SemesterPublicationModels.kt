package com.meetingnotes.app.data

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

const val SEMESTER_PUBLICATION_NAMESPACE = "semester-publications"
const val SEMESTER_PUBLICATION_MAX_MEMBERS = 5_000
const val SEMESTER_PUBLICATION_MAX_REQUEST_BYTES = 2 * 1024 * 1024

class SemesterPublicationValidationException : IllegalArgumentException("整学期发布数据格式无效，原课表已保留")

internal fun semesterPublicationRequire(value: Boolean) {
    if (!value) throw SemesterPublicationValidationException()
}

internal fun validateSemesterPublicationId(value: String) {
    semesterPublicationRequire(Regex("[A-Za-z0-9][A-Za-z0-9._:-]{0,99}").matches(value))
}

private fun publicationRevision(value: Long, allowZero: Boolean = false) {
    semesterPublicationRequire(value in (if (allowZero) 0L else 1L)..PERSONAL_SYNC_MAX_REVISION)
}

private fun publicationData(kind: String, id: String, value: JsonObject) {
    try {
        // Share the confirmed-data whitelist, without assigning a personal-sync
        // item revision or claiming this publication belongs to that namespace.
        PersonalSyncOperation("publication-validation", id, kind, baseRevision = 0L, data = value).validate()
    } catch (_: PersonalSyncValidationException) {
        throw SemesterPublicationValidationException()
    }
}

private fun publicationString(data: JsonObject, key: String): String {
    val value = data[key] as? JsonPrimitive ?: throw SemesterPublicationValidationException()
    semesterPublicationRequire(value.isString)
    return value.content
}

@Serializable
data class SemesterPublicationObject(
    @SerialName("object_id") val objectId: String,
    val data: JsonObject,
)

private fun validatePublicationGraph(
    semesterId: String,
    semester: JsonObject,
    courses: List<SemesterPublicationObject>,
    lessons: List<SemesterPublicationObject>,
) {
    validateSemesterPublicationId(semesterId)
    publicationData("semester", semesterId, semester)
    semesterPublicationRequire(courses.size <= SEMESTER_PUBLICATION_MAX_MEMBERS && lessons.size <= SEMESTER_PUBLICATION_MAX_MEMBERS)
    val courseIds = mutableSetOf<String>()
    courses.forEach { course ->
        validateSemesterPublicationId(course.objectId)
        semesterPublicationRequire(courseIds.add(course.objectId))
        publicationData("course", course.objectId, course.data)
        semesterPublicationRequire(publicationString(course.data, "semester_id") == semesterId)
    }
    val lessonIds = mutableSetOf<String>()
    lessons.forEach { lesson ->
        validateSemesterPublicationId(lesson.objectId)
        semesterPublicationRequire(lessonIds.add(lesson.objectId))
        publicationData("lesson", lesson.objectId, lesson.data)
        semesterPublicationRequire(publicationString(lesson.data, "semester_id") == semesterId)
        semesterPublicationRequire(publicationString(lesson.data, "course_id") in courseIds)
    }
}

@Serializable
data class SemesterPublicationOperation(
    @SerialName("operation_id") val operationId: String,
    @SerialName("expected_revision") val expectedRevision: Long,
    val confirmed: Boolean = true,
    val semester: JsonObject,
    val courses: List<SemesterPublicationObject> = emptyList(),
    val lessons: List<SemesterPublicationObject> = emptyList(),
) {
    fun validate(semesterId: String): SemesterPublicationOperation = apply {
        validateSemesterPublicationId(operationId)
        publicationRevision(expectedRevision, allowZero = true)
        semesterPublicationRequire(confirmed)
        validatePublicationGraph(semesterId, semester, courses, lessons)
    }
}

@Serializable
data class SemesterPublicationMember(
    val kind: String,
    @SerialName("object_id") val objectId: String,
    val revision: Long,
)

@Serializable
data class SemesterPublicationManifest(
    @SerialName("revision_scope") val revisionScope: String,
    val members: List<SemesterPublicationMember>,
    @SerialName("course_count") val courseCount: Int,
    @SerialName("lesson_count") val lessonCount: Int,
)

/** revision is local to this semester publication, never a personal_objects revision. */
@Serializable
data class SemesterPublicationSnapshot(
    val namespace: String,
    @SerialName("personal_sync_linked") val personalSyncLinked: Boolean,
    @SerialName("semester_id") val semesterId: String,
    val revision: Long,
    @SerialName("created_at") val createdAt: String? = null,
    @SerialName("operation_id") val operationId: String,
    val etag: String,
    val semester: JsonObject,
    val courses: List<SemesterPublicationObject>,
    val lessons: List<SemesterPublicationObject>,
    val manifest: SemesterPublicationManifest,
) {
    fun validate(): SemesterPublicationSnapshot = apply {
        semesterPublicationRequire(namespace == SEMESTER_PUBLICATION_NAMESPACE && !personalSyncLinked)
        publicationRevision(revision)
        validateSemesterPublicationId(operationId)
        semesterPublicationRequire(Regex("[a-f0-9]{64}").matches(etag))
        validatePublicationGraph(semesterId, semester, courses, lessons)
        semesterPublicationRequire(manifest.revisionScope == "publication")
        semesterPublicationRequire(manifest.courseCount == courses.size && manifest.lessonCount == lessons.size)
        val expected = mutableSetOf("semester" to semesterId)
        expected.addAll(courses.map { "course" to it.objectId })
        expected.addAll(lessons.map { "lesson" to it.objectId })
        semesterPublicationRequire(manifest.members.size == expected.size)
        manifest.members.forEach { member ->
            semesterPublicationRequire(member.revision == revision && expected.remove(member.kind to member.objectId))
        }
        semesterPublicationRequire(expected.isEmpty())
    }
}

@Serializable
data class SemesterPublicationReceipt(
    val applied: Boolean,
    val snapshot: SemesterPublicationSnapshot,
) {
    fun validate(): SemesterPublicationReceipt = apply {
        semesterPublicationRequire(applied)
        snapshot.validate()
    }
}

/** Normalization may change fields, but never the confirmed graph's member identities. */
internal fun validateSemesterPublicationReceiptFor(
    semesterId: String, operation: SemesterPublicationOperation, receipt: SemesterPublicationReceipt,
) {
    operation.validate(semesterId)
    val snapshot = receipt.validate().snapshot
    semesterPublicationRequire(snapshot.semesterId == semesterId && snapshot.operationId == operation.operationId)
    semesterPublicationRequire(snapshot.revision == operation.expectedRevision + 1L)
    semesterPublicationRequire(snapshot.courses.map { it.objectId }.toSet() == operation.courses.map { it.objectId }.toSet())
    semesterPublicationRequire(snapshot.lessons.map { it.objectId }.toSet() == operation.lessons.map { it.objectId }.toSet())
    semesterPublicationRequire(equivalentSemesterPublicationData("semester", operation.semester, snapshot.semester))
    val courses = operation.courses.associateBy { it.objectId }
    snapshot.courses.forEach { semesterPublicationRequire(
        equivalentSemesterPublicationData("course", courses.getValue(it.objectId).data, it.data)) }
    val lessons = operation.lessons.associateBy { it.objectId }
    snapshot.lessons.forEach { semesterPublicationRequire(
        equivalentSemesterPublicationData("lesson", lessons.getValue(it.objectId).data, it.data)) }
}

@Serializable
data class SemesterPublicationHeader(
    @SerialName("semester_id") val semesterId: String,
    val revision: Long,
    val title: String,
    @SerialName("updated_at") val updatedAt: String? = null,
    @SerialName("course_count") val courseCount: Int,
    @SerialName("lesson_count") val lessonCount: Int,
) {
    fun validate(): SemesterPublicationHeader = apply {
        validateSemesterPublicationId(semesterId)
        publicationRevision(revision)
        semesterPublicationRequire(title.isNotBlank() && title.codePointCount(0, title.length) <= 200)
        semesterPublicationRequire(courseCount in 0..SEMESTER_PUBLICATION_MAX_MEMBERS && lessonCount in 0..SEMESTER_PUBLICATION_MAX_MEMBERS)
    }
}

@Serializable
data class SemesterPublicationPage(
    val items: List<SemesterPublicationHeader>,
    @SerialName("next_cursor") val nextCursor: String? = null,
    val complete: Boolean,
) {
    fun validate(): SemesterPublicationPage = apply {
        semesterPublicationRequire(items.size <= 100 && items.map { it.semesterId }.distinct().size == items.size)
        items.forEach { it.validate() }
        if (complete) {
            semesterPublicationRequire(nextCursor == null)
        } else {
            semesterPublicationRequire(!nextCursor.isNullOrBlank() && nextCursor.length <= 1024 && items.isNotEmpty())
        }
    }
}

@Serializable
data class SemesterPublicationConflict(
    val error: String,
    val current: SemesterPublicationHeader? = null,
    @SerialName("server_revision") val serverRevision: Long? = null,
) {
    fun validate(): SemesterPublicationConflict = apply {
        semesterPublicationRequire(Regex("[a-z][a-z0-9_]{0,79}").matches(error))
        current?.validate()
        serverRevision?.let {
            publicationRevision(it, allowZero = true)
            semesterPublicationRequire(it == (current?.revision ?: 0L))
        }
        if (error == "revision_conflict" || error == "revision_exhausted") {
            semesterPublicationRequire(serverRevision != null)
        }
        if (error == "revision_exhausted") {
            semesterPublicationRequire(current != null && serverRevision == PERSONAL_SYNC_MAX_REVISION)
        }
    }
}
