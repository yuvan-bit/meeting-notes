package com.meetingnotes.app.course

import com.meetingnotes.app.data.SEMESTER_PUBLICATION_MAX_REQUEST_BYTES
import com.meetingnotes.app.data.SemesterPublicationObject
import com.meetingnotes.app.data.SemesterPublicationOperation
import com.meetingnotes.app.data.SemesterPublicationSnapshot
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

internal enum class SemesterPublicationBridgeIssue {
    CONFIRMATION_REQUIRED, INVALID_OPERATION, REQUEST_TOO_LARGE, INVALID_PUBLICATION,
}

internal sealed interface SemesterPublicationPreparation {
    data class Ready(val operation: SemesterPublicationOperation) : SemesterPublicationPreparation
    data class Invalid(val code: SemesterPublicationBridgeIssue) : SemesterPublicationPreparation
    data class InvalidTimetable(val issues: List<SemesterSyncIssue>) : SemesterPublicationPreparation
}

/** Namespace/revision travel with the preview, never as a personal-sync object revision. */
internal data class SemesterPublicationPreview(
    val snapshot: SemesterSnapshot,
    val publicationRevision: Long,
    val etag: String,
)

internal sealed interface SemesterPublicationRead {
    data class Preview(val value: SemesterPublicationPreview) : SemesterPublicationRead
    data class Invalid(val code: SemesterPublicationBridgeIssue) : SemesterPublicationRead
    data class Unsupported(val issues: List<SemesterSyncImportIssue>) : SemesterPublicationRead
}

/** Pure boundary only: neither method persists, uploads, or applies the user's timetable. */
internal object SemesterPublicationBridge {
    private val json = Json { encodeDefaults = true; explicitNulls = true }

    fun prepare(
        snapshot: SemesterSnapshot,
        operationId: String,
        expectedRevision: Long,
        confirmed: Boolean,
    ): SemesterPublicationPreparation {
        if (!confirmed) return SemesterPublicationPreparation.Invalid(SemesterPublicationBridgeIssue.CONFIRMATION_REQUIRED)
        val projection = SemesterSyncProjection.project(snapshot)
        if (projection is SemesterSyncProjectionResult.Failure) {
            return SemesterPublicationPreparation.InvalidTimetable(projection.issues)
        }
        val items = (projection as SemesterSyncProjectionResult.Success).items
        val operation = SemesterPublicationOperation(
            operationId = operationId, expectedRevision = expectedRevision, confirmed = true,
            semester = items.single { it.kind == "semester" }.data,
            courses = items.filter { it.kind == "course" }.map { SemesterPublicationObject(it.objectId, it.data) },
            lessons = items.filter { it.kind == "lesson" }.map { SemesterPublicationObject(it.objectId, it.data) },
        )
        try { operation.validate(snapshot.semesterId) } catch (_: IllegalArgumentException) {
            return SemesterPublicationPreparation.Invalid(SemesterPublicationBridgeIssue.INVALID_OPERATION)
        }
        if (json.encodeToString(operation).toByteArray(Charsets.UTF_8).size > SEMESTER_PUBLICATION_MAX_REQUEST_BYTES) {
            return SemesterPublicationPreparation.Invalid(SemesterPublicationBridgeIssue.REQUEST_TOO_LARGE)
        }
        return SemesterPublicationPreparation.Ready(operation)
    }

    fun preview(publication: SemesterPublicationSnapshot): SemesterPublicationRead {
        try { publication.validate() } catch (_: IllegalArgumentException) {
            return SemesterPublicationRead.Invalid(SemesterPublicationBridgeIssue.INVALID_PUBLICATION)
        }
        val candidates = listOf(SemesterSyncCandidate("semester", publication.semesterId, publication.semester)) +
            publication.courses.map { SemesterSyncCandidate("course", it.objectId, it.data) } +
            publication.lessons.map { SemesterSyncCandidate("lesson", it.objectId, it.data) }
        return when (val result = SemesterSyncImport.projectCandidates(candidates, publication.semesterId)) {
            is SemesterSyncImportResult.Success -> SemesterPublicationRead.Preview(
                SemesterPublicationPreview(result.snapshot, publication.revision, publication.etag))
            is SemesterSyncImportResult.Failure -> SemesterPublicationRead.Unsupported(result.issues)
        }
    }
}
