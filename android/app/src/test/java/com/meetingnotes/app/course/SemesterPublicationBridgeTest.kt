package com.meetingnotes.app.course

import com.meetingnotes.app.data.SEMESTER_PUBLICATION_NAMESPACE
import com.meetingnotes.app.data.SemesterPublicationManifest
import com.meetingnotes.app.data.SemesterPublicationMember
import com.meetingnotes.app.data.SemesterPublicationSnapshot
import org.junit.Assert.*
import org.junit.Test

class SemesterPublicationBridgeTest {
    private fun snapshot(sections: Boolean = false): SemesterSnapshot {
        val row = Lesson("合成课程", "2026-12-14", if (sections) "" else "08:10",
            if (sections) "" else "08:55", "A101", "合成教师", 1,
            if (sections) 1 else null, if (sections) 2 else null)
        return SemesterSnapshot(1, "term", "合成学期", "Asia/Shanghai",
            Semester(2, "2026-12-14", 16, listOf(row), listOf(
                SchoolPeriod("08:10", "08:55"), SchoolPeriod("09:05", "09:50"))),
            listOf(SemesterRowIds("course", "lesson")))
    }

    private fun publication(source: SemesterSnapshot, revision: Long = 7): SemesterPublicationSnapshot {
        val result = SemesterPublicationBridge.prepare(source, "operation", 0, true)
        assertTrue(result is SemesterPublicationPreparation.Ready)
        val operation = (result as SemesterPublicationPreparation.Ready).operation
        return SemesterPublicationSnapshot(SEMESTER_PUBLICATION_NAMESPACE, false, source.semesterId,
            revision, "2026-12-17T00:00:00Z", operation.operationId, "a".repeat(64),
            operation.semester, operation.courses, operation.lessons,
            SemesterPublicationManifest("publication", listOf(
                SemesterPublicationMember("semester", source.semesterId, revision),
                SemesterPublicationMember("course", "course", revision),
                SemesterPublicationMember("lesson", "lesson", revision)), 1, 1))
    }

    @Test fun preparationRequiresConfirmationAndPreservesStableIds() {
        val source = snapshot()
        assertEquals(SemesterPublicationPreparation.Invalid(SemesterPublicationBridgeIssue.CONFIRMATION_REQUIRED),
            SemesterPublicationBridge.prepare(source, "op", 0, false))
        val result = SemesterPublicationBridge.prepare(source, "op", 5, true) as SemesterPublicationPreparation.Ready
        assertEquals(5L, result.operation.expectedRevision)
        assertEquals("op", result.operation.operationId)
        assertEquals("course", result.operation.courses.single().objectId)
        assertEquals("lesson", result.operation.lessons.single().objectId)
    }

    @Test fun invalidTimetableReturnsIssuesWithoutAPartialOperation() {
        val source = snapshot().let { it.copy(semester = it.semester.copy(rows = listOf(
            it.semester.rows.single().copy(teacher = "x".repeat(101))))) }
        val result = SemesterPublicationBridge.prepare(source, "op", 0, true)
        assertTrue(result is SemesterPublicationPreparation.InvalidTimetable)
        assertTrue((result as SemesterPublicationPreparation.InvalidTimetable).issues.any { it.field == "teacher" })
    }

    @Test fun malformedOperationNeverProducesAPreparedUpload() {
        assertEquals(SemesterPublicationPreparation.Invalid(SemesterPublicationBridgeIssue.INVALID_OPERATION),
            SemesterPublicationBridge.prepare(snapshot(), "invalid operation", 0, true))
        assertEquals(SemesterPublicationPreparation.Invalid(SemesterPublicationBridgeIssue.INVALID_OPERATION),
            SemesterPublicationBridge.prepare(snapshot(), "op", -1, true))
    }

    @Test fun completePublicationProducesAPreviewWithItsOwnRevisionNamespace() {
        val original = snapshot()
        val result = SemesterPublicationBridge.preview(publication(original))
        assertTrue(result is SemesterPublicationRead.Preview)
        val value = (result as SemesterPublicationRead.Preview).value
        assertEquals(original, value.snapshot)
        assertEquals(7L, value.publicationRevision)
        assertEquals("a".repeat(64), value.etag)
    }

    @Test fun sectionOnlyRoundTripNeverMaterializesSchoolClockTimes() {
        val original = snapshot(sections = true)
        val result = SemesterPublicationBridge.preview(publication(original)) as SemesterPublicationRead.Preview
        assertEquals(original, result.value.snapshot)
        assertEquals("", result.value.snapshot.semester.rows.single().start)
        assertEquals(1, result.value.snapshot.semester.rows.single().periodStart)
    }

    @Test fun incompleteManifestOrDifferentNamespaceCannotProduceAPreview() {
        val complete = publication(snapshot())
        for (invalid in listOf(
            complete.copy(namespace = "personal-sync"),
            complete.copy(personalSyncLinked = true),
            complete.copy(lessons = emptyList()),
            complete.copy(manifest = complete.manifest.copy(members = complete.manifest.members.dropLast(1))),
            complete.copy(manifest = complete.manifest.copy(revisionScope = "personal")),
        )) {
            assertEquals(SemesterPublicationRead.Invalid(SemesterPublicationBridgeIssue.INVALID_PUBLICATION),
                SemesterPublicationBridge.preview(invalid))
        }
    }

    @Test fun oversizedWholePublicationCannotBeSilentlySplitIntoPartialUploads() {
        val original = snapshot()
        val rows = (0 until 4000).map { i -> original.semester.rows.single().copy(
            title = "T".repeat(180) + i, teacher = "N".repeat(100), location = "L".repeat(200)) }
        val source = original.copy(semester = original.semester.copy(rows = rows),
            rowIds = rows.indices.map { SemesterRowIds("course-" + it, "lesson-" + it) })
        assertEquals(SemesterPublicationPreparation.Invalid(SemesterPublicationBridgeIssue.REQUEST_TOO_LARGE),
            SemesterPublicationBridge.prepare(source, "op", 0, true))
    }
}
