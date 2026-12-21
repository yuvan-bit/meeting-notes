package com.meetingnotes.app.course

import java.time.ZonedDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RecordingAutoTitleTest {
    private val zone = "Asia/Shanghai"
    private fun at(text: String): Long = ZonedDateTime.parse(text).toInstant().toEpochMilli()

    private val term = Semester(
        version = 2,
        monday = "2026-12-14",
        weeks = 4,
        rows = listOf(
            Lesson("高等数学", "2026-12-21", "08:00", "09:40", "A101", "张老师", 2),
            Lesson("线性代数", "2026-12-21", "10:00", "11:40", "B202", "李老师", 2),
        ),
        periods = listOf(SchoolPeriod("08:00", "08:45"), SchoolPeriod("08:55", "09:40")),
    )

    @Test fun lessonMatchFormatsDateAndTimeWithCourseName() {
        assertEquals(
            "2026-12-21 08:15 高等数学",
            RecordingAutoTitle.titleFor(at("2026-12-21T08:15:00+08:00"), term, zone),
        )
        assertEquals(
            "2026-12-21 10:00 线性代数",
            RecordingAutoTitle.titleFor(at("2026-12-21T10:00:00+08:00"), term, zone),
        )
        assertEquals(
            "2026-12-21 09:39 高等数学",
            RecordingAutoTitle.titleFor(at("2026-12-21T09:39:59+08:00"), term, zone),
        )
    }

    @Test fun noMatchingLessonKeepsOnlyDateTime() {
        assertEquals("2026-12-21 09:40", RecordingAutoTitle.titleFor(at("2026-12-21T09:40:00+08:00"), term, zone))
        assertEquals("2026-12-21 07:59", RecordingAutoTitle.titleFor(at("2026-12-21T07:59:59+08:00"), term, zone))
        assertEquals("2026-12-21 12:00", RecordingAutoTitle.titleFor(at("2026-12-21T12:00:00+08:00"), term, zone))
        assertEquals("2026-12-22 08:30", RecordingAutoTitle.titleFor(at("2026-12-22T08:30:00+08:00"), term, zone))
        assertEquals("2026-12-21 08:15", RecordingAutoTitle.titleFor(at("2026-12-21T08:15:00+08:00"), null, zone))
    }

    @Test fun sectionBasedLessonsResolveThroughSchoolPeriods() {
        val sections = Semester(
            version = 2, monday = "2026-12-21", weeks = 2,
            rows = listOf(Lesson("大学物理", "2026-12-22", "", "", "实验楼", "王老师", 1, 1, 2)),
            periods = listOf(SchoolPeriod("08:00", "08:45"), SchoolPeriod("08:55", "09:40")),
        )
        assertEquals(
            "2026-12-22 09:00 大学物理",
            RecordingAutoTitle.titleFor(at("2026-12-22T09:00:00+08:00"), sections, zone),
        )
        assertEquals(
            "2026-12-22 09:50",
            RecordingAutoTitle.titleFor(at("2026-12-22T09:50:00+08:00"), sections, zone),
        )
    }

    @Test fun overlappingLessonsPickDeterministicallyByStartThenTitle() {
        val conflict = term.copy(rows = term.rows + Lesson("概率论", "2026-12-21", "08:30", "10:10", "", "", 2))
        assertEquals(
            "2026-12-21 08:40 高等数学",
            RecordingAutoTitle.titleFor(at("2026-12-21T08:40:00+08:00"), conflict, zone),
        )
    }

    @Test fun titleSourceClassificationProtectsManualNames() {
        assertTrue(RecordingAutoTitle.isLegacyUntitled(""))
        assertTrue(RecordingAutoTitle.isLegacyUntitled("  未命名录音 12-20 19:35"))
        assertFalse(RecordingAutoTitle.isLegacyUntitled("期末复习"))
        assertTrue(RecordingAutoTitle.isAutoFormat("2026-12-21 08:15"))
        assertTrue(RecordingAutoTitle.isAutoFormat("2026-12-21 08:15 高等数学"))
        assertFalse(RecordingAutoTitle.isAutoFormat("2026-12-21 08:15 "))
        assertFalse(RecordingAutoTitle.isAutoFormat("2026-12-21 08:15 高等\n数学"))
        assertTrue(RecordingAutoTitle.isManaged("未命名录音 12-20 19:35", false))
        assertTrue(RecordingAutoTitle.isManaged("2026-12-21 08:15 高等数学", false))
        assertTrue(RecordingAutoTitle.isManaged("期末复习", true))
        assertFalse(RecordingAutoTitle.isManaged("期末复习", false))
    }

    @Test fun longCourseNameIsTruncatedToServerTitleLimit() {
        val longName = "高等数学".repeat(90)
        val title = RecordingAutoTitle.titleFor(
            at("2026-12-21T08:15:00+08:00"),
            term.copy(rows = listOf(Lesson(longName, "2026-12-21", "08:00", "09:40", "", "", 2))),
            zone,
        )
        assertEquals(200, title.codePointCount(0, title.length))
        assertTrue(title.startsWith("2026-12-21 08:15 高等数学"))
    }
}
