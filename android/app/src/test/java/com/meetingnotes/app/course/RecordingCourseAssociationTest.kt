package com.meetingnotes.app.course

import com.meetingnotes.app.data.RecordingSegment
import com.meetingnotes.app.data.RecordingTimeline
import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RecordingCourseAssociationTest {
    private fun row(start: String = "08:00", end: String = "09:00", date: String = "2026-12-14", title: String = "同名课") =
        Lesson(title, date, start, end, "A101", "教师", 1)
    private fun snapshot(vararg rows: Lesson, zone: String = "Asia/Shanghai") = SemesterSnapshot(
        1, "semester-1", "测试学期", zone, Semester(2, "2026-12-14", 1, rows.toList()),
        rows.indices.map { SemesterRowIds("course-$it", "lesson-$it") },
    )
    private fun timeline(start: String = "2026-12-14T00:15:00Z", end: String = "2026-12-14T00:45:00Z"): RecordingTimeline {
        val s = Instant.parse(start)
        val e = Instant.parse(end)
        return RecordingTimeline(startedAt = start, endedAt = end, deviceStartedAtMs = s.toEpochMilli(),
            deviceEndedAtMs = e.toEpochMilli(), timezone = "Asia/Shanghai",
            segments = listOf(RecordingSegment(start, end, 0L, e.toEpochMilli() - s.toEpochMilli())))
    }
    private fun evidence(timeline: RecordingTimeline, error: Long = 0L, verified: Boolean = true) =
        RecordingCourseUtcEvidence(RecordingCourseAssociationEngine.timelineSha256(timeline), error, verified)

    @Test fun defaultDeviceTimeOnlyGivesCandidate() {
        val result = RecordingCourseAssociationEngine.match(timeline(), snapshot(row()))
        assertEquals(RecordingCourseMatchReason.UNVERIFIED_TIME, result.reason)
        assertEquals("lesson-0", result.candidates.single().course.lessonId)
        assertNull(result.automatic)
    }

    @Test fun boundEvidenceAndFullContainmentPermitUniqueMatch() {
        val timeline = timeline()
        val result = RecordingCourseAssociationEngine.match(timeline, snapshot(row()), evidence(timeline, 1000L))
        assertEquals(RecordingCourseMatchReason.VERIFIED_UNIQUE, result.reason)
        assertEquals("course-0", result.automatic!!.courseId)
    }

    @Test fun relativeServerTimeIsNotUtcEvidence() {
        val timeline = timeline()
        val result = RecordingCourseAssociationEngine.match(timeline, snapshot(row()), evidence(timeline, verified = false))
        assertNull(result.automatic)
        assertEquals(RecordingCourseMatchReason.UNVERIFIED_TIME, result.reason)
    }

    @Test fun evidenceCannotBeReusedForDifferentTimeline() {
        val original = timeline()
        val changed = timeline(end = "2026-12-14T00:40:00Z")
        assertNull(RecordingCourseAssociationEngine.match(changed, snapshot(row()), evidence(original)).automatic)
    }

    @Test fun clockChangeDisallowsAutomaticDespiteEvidence() {
        val timeline = timeline().copy(clockStatus = "device_clock_changed")
        assertNull(RecordingCourseAssociationEngine.match(timeline, snapshot(row()), evidence(timeline)).automatic)
    }

    @Test fun noTimelineNeverUsesDurationOrCreatedDate() {
        val result = RecordingCourseAssociationEngine.match(null, snapshot(row()))
        assertEquals(RecordingCourseMatchReason.MISSING_TIMELINE, result.reason)
        assertTrue(result.candidates.isEmpty())
    }

    @Test fun missingSemesterIsExplicit() {
        assertEquals(RecordingCourseMatchReason.MISSING_SEMESTER,
            RecordingCourseAssociationEngine.match(timeline(), null).reason)
    }

    @Test fun overlapKeepsWholeObservedAudioBoundsWithoutInterpolation() {
        val timeline = timeline(start = "2026-12-13T23:50:00Z", end = "2026-12-14T00:20:00Z")
        val overlap = RecordingCourseAssociationEngine.match(timeline, snapshot(row())).candidates.single().overlaps.single()
        assertEquals(Instant.parse("2026-12-14T00:00:00Z"), overlap.startedAt)
        assertEquals(0L, overlap.segmentAudioStartMs)
        assertEquals(1800000L, overlap.segmentAudioEndMs)
    }

    @Test fun partialOverlapDoesNotAutomaticallyAssign() {
        val timeline = timeline(start = "2026-12-13T23:50:00Z", end = "2026-12-14T00:20:00Z")
        val result = RecordingCourseAssociationEngine.match(timeline, snapshot(row()), evidence(timeline))
        assertEquals(RecordingCourseMatchReason.PARTIAL_COVERAGE, result.reason)
        assertNull(result.automatic)
    }

    @Test fun overlappingClassesStayDistinctDespiteSameTitle() {
        val timeline = timeline()
        val result = RecordingCourseAssociationEngine.match(timeline, snapshot(row(), row("08:10", "08:50")), evidence(timeline))
        assertEquals(RecordingCourseMatchReason.MULTIPLE_LESSONS, result.reason)
        assertEquals(2, result.candidates.map { it.course.courseId }.distinct().size)
        assertNull(result.automatic)
    }

    @Test fun recordingAcrossClassesOffersBothWithoutCopyingAudio() {
        val timeline = timeline(end = "2026-12-14T01:30:00Z")
        val result = RecordingCourseAssociationEngine.match(timeline, snapshot(row(), row("09:00", "10:00")), evidence(timeline))
        assertEquals(2, result.candidates.size)
        assertNull(result.automatic)
    }

    @Test fun pausedIntervalDoesNotMatchClass() {
        val first = RecordingSegment("2026-12-14T00:15:00Z", "2026-12-14T00:30:00Z", 0L, 900000L)
        val last = RecordingSegment("2026-12-14T02:15:00Z", "2026-12-14T02:30:00Z", 900000L, 1800000L)
        val timeline = timeline(end = "2026-12-14T02:30:00Z").copy(segments = listOf(first, last))
        val result = RecordingCourseAssociationEngine.match(timeline, snapshot(row("09:00", "10:00")), evidence(timeline))
        assertTrue(result.candidates.isEmpty())
        assertEquals(RecordingCourseMatchReason.NO_MATCH, result.reason)
    }

    @Test fun interruptedEndNeverInventsLastInterval() {
        val base = timeline()
        val timeline = base.copy(endedAt = null, deviceEndedAtMs = null, interrupted = true,
            segments = base.segments + RecordingSegment("2026-12-14T01:15:00Z", audioStartMs = 1800000L))
        val result = RecordingCourseAssociationEngine.match(timeline, snapshot(row(), row("09:00", "10:00")), evidence(timeline))
        assertEquals(RecordingCourseMatchReason.INCOMPLETE_TIMELINE, result.reason)
        assertEquals(1, result.candidates.size)
        assertNull(result.automatic)
    }

    @Test fun unknownSectionClockDoesNotUseSchoolPeriods() {
        val timeline = timeline()
        val term = snapshot(row("", "").copy(periodStart = 1, periodEnd = 2)).let { snapshot ->
            snapshot.copy(semester = snapshot.semester.copy(periods = listOf(SchoolPeriod("08:00", "09:00"), SchoolPeriod("09:00", "10:00"))))
        }
        val result = RecordingCourseAssociationEngine.match(timeline, term, evidence(timeline))
        assertEquals(RecordingCourseMatchReason.UNKNOWN_LESSON_TIME, result.reason)
        assertTrue(result.candidates.isEmpty())
    }

    @Test fun unknownSameDayClockPreventsUniqueAutomatic() {
        val timeline = timeline()
        val term = snapshot(row(), row("", "", title = "未知课").copy(periodStart = 3, periodEnd = 4))
        assertNull(RecordingCourseAssociationEngine.match(timeline, term, evidence(timeline)).automatic)
    }

    @Test fun uncertaintyCrossingBoundaryPreventsAutomatic() {
        val timeline = timeline(start = "2026-12-14T00:00:00Z")
        val result = RecordingCourseAssociationEngine.match(timeline, snapshot(row()), evidence(timeline, 1L))
        assertEquals(RecordingCourseMatchReason.PARTIAL_COVERAGE, result.reason)
    }

    @Test fun excessiveOrNegativeUncertaintyIsUnverified() {
        val timeline = timeline()
        listOf(-1L, 60001L).forEach { error ->
            assertEquals(RecordingCourseMatchReason.UNVERIFIED_TIME,
                RecordingCourseAssociationEngine.match(timeline, snapshot(row()), evidence(timeline, error)).reason)
        }
    }

    @Test fun invalidOffsetsAndReversedTimesAreRejected() {
        val base = timeline()
        val invalid = base.copy(segments = listOf(base.segments.single().copy(audioStartMs = 7L)))
        assertEquals(RecordingCourseMatchReason.INVALID_TIMELINE, RecordingCourseAssociationEngine.match(invalid, snapshot(row())).reason)
        val reversed = base.copy(segments = listOf(base.segments.single().copy(endedAt = "2026-12-14T00:01:00Z")))
        assertEquals(RecordingCourseMatchReason.INVALID_TIMELINE, RecordingCourseAssociationEngine.match(reversed, snapshot(row())).reason)
    }

    @Test fun forgedDeviceWallAndOverlappingSegmentsAreRejected() {
        val base = timeline()
        assertEquals(RecordingCourseMatchReason.INVALID_TIMELINE,
            RecordingCourseAssociationEngine.match(base.copy(deviceStartedAtMs = 1L), snapshot(row())).reason)
        val overlap = base.copy(segments = base.segments + base.segments.single().copy(audioStartMs = 1800000L, audioEndMs = 3600000L))
        assertEquals(RecordingCourseMatchReason.INVALID_TIMELINE, RecordingCourseAssociationEngine.match(overlap, snapshot(row())).reason)
    }

    @Test fun invalidIdsOrTimezoneRefuseWholeSemester() {
        val base = snapshot(row())
        assertEquals(RecordingCourseMatchReason.INVALID_SEMESTER,
            RecordingCourseAssociationEngine.match(timeline(), base.copy(rowIds = emptyList())).reason)
        assertEquals(RecordingCourseMatchReason.INVALID_SEMESTER,
            RecordingCourseAssociationEngine.match(timeline(), base.copy(timezone = "unknown")).reason)
    }

    @Test fun dstOverlapDoesNotGuessAnOffset() {
        val row = row("01:10", "01:50", "2026-11-01")
        val snapshot = snapshot(row, zone = "America/New_York").let {
            it.copy(semester = it.semester.copy(monday = "2026-10-26"))
        }
        val timeline = timeline("2026-11-01T05:15:00Z", "2026-11-01T05:45:00Z")
        assertEquals(RecordingCourseMatchReason.INVALID_SEMESTER,
            RecordingCourseAssociationEngine.match(timeline, snapshot, evidence(timeline)).reason)
    }

    @Test fun endpointTouchIsNotOverlap() {
        val timeline = timeline(start = "2026-12-14T01:00:00Z", end = "2026-12-14T01:15:00Z")
        val result = RecordingCourseAssociationEngine.match(timeline, snapshot(row()), evidence(timeline))
        assertEquals(RecordingCourseMatchReason.NO_MATCH, result.reason)
        assertTrue(result.candidates.isEmpty())
    }
}
