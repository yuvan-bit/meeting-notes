package com.meetingnotes.app.course

import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SemesterCalendarTest {
    private fun lesson(date: String, start: String, end: String, title: String = "课程", week: Int = 1) =
        Lesson(title, date, start, end, "A101", "教师", week)

    @Test
    fun weekContainsSevenCalendarDaysAndSortsLessonsByStartTime() {
        val term = Semester(
            version = 1,
            monday = "2026-12-14",
            weeks = 2,
            rows = listOf(
                lesson("2026-12-14", "10:00", "11:00", "下午课"),
                lesson("2026-12-14", "08:00", "09:00", "早课"),
                lesson("2026-12-16", "13:00", "14:00", "周三课"),
                lesson("2026-12-21", "09:00", "10:00", "第二周课", week = 2),
            ),
        )

        val firstWeek = term.daysForWeek(1)

        assertEquals(7, firstWeek.size)
        assertEquals(LocalDate.parse("2026-12-14"), firstWeek.first().date)
        assertEquals(LocalDate.parse("2026-12-20"), firstWeek.last().date)
        assertEquals(listOf("早课", "下午课"), firstWeek.first().lessons.map { it.title })
        assertEquals("周三课", firstWeek[2].lessons.single().title)
        assertTrue(firstWeek.last().lessons.isEmpty())
        assertEquals("第二周课", term.daysForWeek(2).first().lessons.single().title)
    }

    @Test
    fun weekContainingUsesMondayBoundariesAndAnExclusiveTermEnd() {
        val term = Semester(1, "2026-12-28", 2, emptyList())

        assertEquals(null, term.weekContaining(LocalDate.parse("2026-12-27")))
        assertEquals(1, term.weekContaining(LocalDate.parse("2026-12-28")))
        assertEquals(1, term.weekContaining(LocalDate.parse("2027-01-03")))
        assertEquals(2, term.weekContaining(LocalDate.parse("2027-01-04")))
        assertEquals(2, term.weekContaining(LocalDate.parse("2027-01-10")))
        assertEquals(null, term.weekContaining(LocalDate.parse("2027-01-11")))
    }

    @Test
    fun overlappingLessonsAreMarkedAndBackToBackLessonsAreAllowed() {
        val lessons = listOf(
            lesson("2026-12-14", "08:00", "09:00", "第一节"),
            lesson("2026-12-14", "08:30", "09:30", "冲突课程"),
            lesson("2026-12-14", "09:00", "10:00", "连续冲突"),
            lesson("2026-12-14", "10:00", "11:00", "下一节"),
        )

        assertEquals(setOf(0, 1, 2), conflictingLessonIndexes(lessons))
        assertTrue(conflictingLessonIndexes(lessons.drop(2)).isEmpty())
    }

    @Test
    fun overlappingIntervalsAreFoundWhenInputIsUnsortedAndNested() {
        val lessons = listOf(
            lesson("2026-12-14", "11:00", "12:00", "被包含课程"),
            lesson("2026-12-14", "08:00", "14:00", "长课"),
            lesson("2026-12-14", "09:00", "10:00", "短课"),
            lesson("2026-12-14", "14:00", "15:00", "紧接课程"),
        )

        assertEquals(setOf(0, 1, 2), conflictingLessonIndexes(lessons))
    }

    @Test(expected = IllegalArgumentException::class)
    fun weekOutsideSemesterIsRejected() {
        Semester(1, "2026-12-14", 2, emptyList()).daysForWeek(3)
    }

    @Test
    fun sectionOnlyDaysSortByPeriodAndUseInclusivePeriodConflictRanges() {
        val first = lesson("2026-12-14", "", "", "A").copy(periodStart = 1, periodEnd = 2)
        val overlap = lesson("2026-12-14", "", "", "B").copy(periodStart = 2, periodEnd = 3)
        val following = lesson("2026-12-14", "", "", "C").copy(periodStart = 4, periodEnd = 5)
        val term = Semester(2, "2026-12-14", 2, listOf(following, overlap, first))

        assertEquals(listOf(first, overlap, following), term.daysForWeek(1).first().lessons)
        assertEquals(setOf(1, 2), conflictingLessonIndexes(term.rows))
    }

    @Test
    fun realTimesTakePriorityAndUnknownMixedSchedulesDoNotCreateGuessedConflicts() {
        val first = lesson("2026-12-14", "08:10", "08:30", "A").copy(periodStart = 1, periodEnd = 1)
        val second = lesson("2026-12-14", "08:30", "08:55", "B").copy(periodStart = 1, periodEnd = 1)
        val unknown = lesson("2026-12-14", "", "", "C").copy(periodStart = 2, periodEnd = 2)
        val clockOnly = lesson("2026-12-14", "09:00", "10:00", "D")

        assertTrue(conflictingLessonIndexes(listOf(first, second, unknown, clockOnly)).isEmpty())
    }
}
