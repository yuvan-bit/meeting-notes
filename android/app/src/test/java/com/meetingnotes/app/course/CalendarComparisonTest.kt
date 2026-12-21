package com.meetingnotes.app.course

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CalendarComparisonTest {
    private val clockLesson = Lesson("合成课程", "2026-09-07", "08:10", "09:50", "A101", "", 1)
    private val sectionLesson = clockLesson.copy(start = "", end = "", teacher = "示例教师", periodStart = 1, periodEnd = 2)
    private val periods = listOf(SchoolPeriod("08:10", "08:55"), SchoolPeriod("09:05", "09:50"))
    private fun term(rows: List<Lesson>, slots: List<SchoolPeriod> = emptyList(), version: Int = 2) =
        Semester(version, "2026-09-07", 18, rows, periods = slots)

    @Test fun sectionAndClockRepresentationsOfTheSameLessonDoNotCountAsChanges() {
        val saved = term(listOf(sectionLesson), periods)
        assertEquals(CalendarLessonChanges(0, 0), compareCalendarLessons(saved, listOf(clockLesson)))
    }

    @Test fun explicitCourseTimesTakePrecedenceOverTheSchoolSchedule() {
        val saved = term(listOf(sectionLesson.copy(start = "08:25", end = "10:00")), periods)
        assertEquals(CalendarLessonChanges(0, 0),
            compareCalendarLessons(saved, listOf(clockLesson.copy(start = "08:25", end = "10:00"))))
        assertEquals(CalendarLessonChanges(1, 1), compareCalendarLessons(saved, listOf(clockLesson)))
    }

    @Test fun changedClockTimesStillCountAsDifferentArrangements() {
        val saved = term(listOf(sectionLesson), periods)
        assertEquals(CalendarLessonChanges(1, 1),
            compareCalendarLessons(saved, listOf(clockLesson.copy(start = "10:10", end = "11:50"))))
    }

    @Test fun unknownOrPartiallyResolvedClockTimesDoNotProduceDefiniteCounts() {
        for (slots in listOf(emptyList(), periods.take(1))) {
            val saved = term(listOf(sectionLesson, clockLesson.copy(title = "另一门课")), slots)
            assertNull(compareCalendarLessons(saved, listOf(clockLesson)))
        }
        assertNull(compareCalendarLessons(term(listOf(clockLesson)), listOf(sectionLesson)))
    }

    @Test fun legacySavedClockLessonsRemainComparableAfterReopening() {
        val original = term(listOf(clockLesson.copy(teacher = "示例教师")), version = 1)
        val reopened = Semester.read(Json.encodeToString(original).byteInputStream())
        assertEquals(CalendarLessonChanges(0, 0), compareCalendarLessons(reopened, listOf(clockLesson)))
        assertEquals(CalendarLessonChanges(1, 1),
            compareCalendarLessons(reopened, listOf(clockLesson.copy(location = "B202"))))
    }

    @Test fun dateTitleAndLocationRemainPartOfTheComparison() {
        val saved = term(listOf(clockLesson))
        for (changed in listOf(clockLesson.copy(date = "2026-09-08"),
            clockLesson.copy(title = "另一门课"), clockLesson.copy(location = "B202"))) {
            assertEquals(CalendarLessonChanges(1, 1), compareCalendarLessons(saved, listOf(changed)))
        }
    }
}
