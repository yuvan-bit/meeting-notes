package com.meetingnotes.app.data

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.*
import org.junit.Test

class SemesterPublicationModelsTest {
    private fun obj(value: String) = Json.parseToJsonElement(value) as JsonObject
    private val semester = obj("""{"title":"合成学期","monday":"2026-12-14","weeks":16,"timezone":"Asia/Shanghai","periods":[]}""")
    private val course = SemesterPublicationObject("synthetic-course", obj("""{"semester_id":"synthetic-term","title":"合成课程"}"""))
    private val lesson = SemesterPublicationObject("synthetic-lesson", obj("""{"semester_id":"synthetic-term","course_id":"synthetic-course","date":"2026-12-17","week":1,"period_start":3,"period_end":4}"""))
    private fun operation() = SemesterPublicationOperation("synthetic-op", 0L, semester = semester, courses = listOf(course), lessons = listOf(lesson))
    private fun snapshot() = SemesterPublicationSnapshot(
        SEMESTER_PUBLICATION_NAMESPACE, false, "synthetic-term", 1L, operationId = "synthetic-op", etag = "a".repeat(64),
        semester = semester, courses = listOf(course), lessons = listOf(lesson),
        manifest = SemesterPublicationManifest("publication", listOf(
            SemesterPublicationMember("semester", "synthetic-term", 1L),
            SemesterPublicationMember("course", "synthetic-course", 1L),
            SemesterPublicationMember("lesson", "synthetic-lesson", 1L),
        ), 1, 1),
    )
    private fun header() = SemesterPublicationHeader("synthetic-term", 1L, "合成学期", courseCount = 1, lessonCount = 1)

    @Test fun snapshotKeepsPublicationRevisionScopeAndSectionOnlyTimesUnknown() {
        operation().validate("synthetic-term")
        val read = Json.decodeFromString<SemesterPublicationSnapshot>(Json.encodeToString(snapshot())).validate()
        assertEquals("semester-publications", read.namespace)
        assertFalse(read.personalSyncLinked)
        assertEquals("publication", read.manifest.revisionScope)
        assertNull(read.lessons.single().data["started_at"])
        assertNull(read.lessons.single().data["timezone"])
        SemesterPublicationReceipt(true, read).validate()
    }

    @Test fun publicationGraphRejectsDuplicatesForeignTermsAndDanglingCourseIds() {
        invalid { operation().copy(courses = listOf(course, course)).validate("synthetic-term") }
        invalid { operation().copy(lessons = listOf(lesson, lesson)).validate("synthetic-term") }
        invalid { operation().validate("another-term") }
        invalid { operation().copy(courses = emptyList()).validate("synthetic-term") }
        invalid { operation().copy(confirmed = false).validate("synthetic-term") }
        invalid { operation().copy(expectedRevision = -1L).validate("synthetic-term") }
        invalid { operation().copy(expectedRevision = PERSONAL_SYNC_MAX_REVISION + 1L).validate("synthetic-term") }
        invalid { operation().copy(operationId = "../wrong").validate("synthetic-term") }
        val contaminated = obj("""{"semester_id":"synthetic-term","title":"合成课程","cookie":"synthetic"}""")
        invalid { operation().copy(courses = listOf(course.copy(data = contaminated))).validate("synthetic-term") }
    }

    @Test fun manifestMustExactlyCoverEveryMemberAtThePublicationRevision() {
        val value = snapshot()
        invalid { value.copy(namespace = "personal-sync").validate() }
        invalid { value.copy(personalSyncLinked = true).validate() }
        invalid { value.copy(manifest = value.manifest.copy(revisionScope = "personal_objects")).validate() }
        invalid { value.copy(manifest = value.manifest.copy(members = value.manifest.members.drop(1))).validate() }
        invalid { value.copy(manifest = value.manifest.copy(members = value.manifest.members + value.manifest.members.first())).validate() }
        invalid { value.copy(manifest = value.manifest.copy(members = value.manifest.members.map { it.copy(revision = 2L) })).validate() }
        invalid { value.copy(manifest = value.manifest.copy(courseCount = 2)).validate() }
        invalid { value.copy(etag = "opaque-tag").validate() }
        invalid { value.copy(etag = "A".repeat(64)).validate() }
    }

    @Test fun headerPagesDoNotInventPersonalSyncCheckpointSemantics() {
        val first = SemesterPublicationPage(listOf(header()), "opaque-cursor", false).validate()
        assertFalse(first.complete)
        SemesterPublicationPage(emptyList(), null, true).validate()
        SemesterPublicationPage(listOf(header()), null, true).validate()
        invalid { first.copy(complete = true).validate() }
        invalid { first.copy(nextCursor = null).validate() }
        invalid { first.copy(nextCursor = " ").validate() }
        invalid { first.copy(items = emptyList()).validate() }
        invalid { first.copy(items = listOf(header(), header())).validate() }
    }

    @Test fun countBoundariesAndHeaderConflictRevisionAreValidatedSeparately() {
        header().copy(courseCount = 5_000, lessonCount = 5_000).validate()
        invalid { header().copy(courseCount = 5_001).validate() }
        invalid { header().copy(lessonCount = -1).validate() }
        invalid { operation().copy(courses = List(5_001) { course.copy(objectId = "c$it") }).validate("synthetic-term") }
        SemesterPublicationConflict("revision_conflict", header(), 1L).validate()
        SemesterPublicationConflict("operation_id_reused").validate()
        invalid { SemesterPublicationConflict("revision_conflict", header(), 0L).validate() }
        invalid { SemesterPublicationReceipt(false, snapshot()).validate() }
    }

    @Test fun conflictRevisionDescribesThisSemesterAndNeverAGlobalWatermark() {
        SemesterPublicationConflict("revision_conflict", null, 0L).validate()
        SemesterPublicationConflict("revision_exhausted", header().copy(revision = PERSONAL_SYNC_MAX_REVISION),
            PERSONAL_SYNC_MAX_REVISION).validate()
        invalid { SemesterPublicationConflict("revision_conflict", header(), 2L).validate() }
        invalid { SemesterPublicationConflict("revision_conflict", null, 1L).validate() }
        invalid { SemesterPublicationConflict("revision_conflict", header(), null).validate() }
        invalid { SemesterPublicationConflict("revision_exhausted", header(), 1L).validate() }
        invalid { SemesterPublicationConflict("revision_exhausted", null, 0L).validate() }
    }

    @Test fun headerTitleUsesTheServersUnicodeCodePointLimit() {
        header().copy(title = "📚".repeat(200)).validate()
        invalid { header().copy(title = "📚".repeat(201)).validate() }
        invalid { header().copy(title = "学".repeat(201)).validate() }
    }

    private fun invalid(block: () -> Unit) {
        try { block(); fail("Expected publication validation failure") } catch (_: SemesterPublicationValidationException) { }
    }
}
