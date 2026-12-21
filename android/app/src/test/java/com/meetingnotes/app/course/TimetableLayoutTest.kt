package com.meetingnotes.app.course

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TimetableLayoutTest {
    private fun lesson(title: String, start: String, end: String) =
        Lesson(title, "2026-12-14", start, end, "A101", "教师", 1)

    @Test
    fun realMinutePositionsAndDurationsArePreserved() {
        val course = lesson("设计基础", "08:10", "09:55")

        assertEquals(
            listOf(TimetablePlacement(course, 0, 1, 490, 105)),
            layoutTimetableDay(listOf(course)),
        )
    }

    @Test
    fun backToBackCoursesUseFullWidthWithoutAConflict() {
        val placements = layoutTimetableDay(listOf(
            lesson("第二门课", "09:00", "10:00"),
            lesson("第一门课", "08:00", "09:00"),
        ))

        assertEquals(listOf("第一门课", "第二门课"), placements.map { it.lesson.title })
        assertTrue(placements.all { it.lane == 0 && it.laneCount == 1 })
    }

    @Test
    fun chainedOverlapUsesTwoLanesAndKeepsTheGroupWidth() {
        val placements = layoutTimetableDay(listOf(
            lesson("A", "08:00", "09:00"),
            lesson("B", "08:30", "09:30"),
            lesson("C", "09:00", "10:00"),
            lesson("D", "10:00", "11:00"),
        ))

        assertEquals(listOf(0, 1, 0, 0), placements.map { it.lane })
        assertEquals(listOf(2, 2, 2, 1), placements.map { it.laneCount })
        assertNoCardsCoverEachOther(placements)
    }

    @Test
    fun nestedIntervalsReuseTheLowestAvailableLane() {
        val placements = layoutTimetableDay(listOf(
            lesson("全天项目", "08:00", "14:00"),
            lesson("晨间讨论", "09:00", "10:00"),
            lesson("工作坊", "09:30", "12:00"),
            lesson("午前讨论", "10:00", "11:00"),
            lesson("午后讨论", "12:00", "13:00"),
        ))

        assertEquals(listOf(0, 1, 2, 1, 1), placements.map { it.lane })
        assertTrue(placements.all { it.laneCount == 3 })
        assertNoCardsCoverEachOther(placements)
    }

    @Test
    fun sameStartTimesHaveStablePositionsRegardlessOfInputOrder() {
        val input = listOf(
            lesson("C", "08:00", "10:00"),
            lesson("B", "08:00", "09:00"),
            lesson("A", "08:00", "09:00"),
        )

        val placements = layoutTimetableDay(input)

        assertEquals(placements, layoutTimetableDay(input.reversed()))
        assertEquals(listOf("A", "B", "C"), placements.map { it.lesson.title })
        assertEquals(listOf(0, 1, 2), placements.map { it.lane })
        assertTrue(placements.all { it.laneCount == 3 })
        assertNoCardsCoverEachOther(placements)
    }

    @Test
    fun emptyWeekHasAUsefulDefaultTimeAxis() {
        assertTrue(layoutTimetableDay(emptyList()).isEmpty())
        assertEquals(TimetableRange(480, 1200), timetableRange(emptyList()))
    }

    @Test
    fun timeAxisRoundsOutwardsWithoutInventingSchoolPeriods() {
        val courses = listOf(
            lesson("早课", "07:45", "09:15"),
            lesson("晚课", "19:10", "21:20"),
        )

        assertEquals(TimetableRange(420, 1320), timetableRange(courses))
        assertEquals(TimetableRange(480, 540), timetableRange(listOf(lesson("整点课", "08:00", "09:00"))))
    }

    @Test
    fun midnightAndTheLastMinuteOfTheDayRemainVisible() {
        val courses = listOf(
            lesson("零点课程", "00:00", "00:01"),
            lesson("夜间课程", "23:00", "23:59"),
        )

        assertEquals(TimetableRange(0, 1440), timetableRange(courses))
        assertEquals(listOf(1, 59), layoutTimetableDay(courses).map { it.durationMinutes })
    }

    @Test(expected = IllegalArgumentException::class)
    fun backwardsCourseCannotProduceANegativeCardHeight() {
        layoutTimetableDay(listOf(lesson("无效时间", "10:00", "09:00")))
    }

    private fun assertNoCardsCoverEachOther(placements: List<TimetablePlacement>) {
        placements.forEachIndexed { index, first ->
            placements.drop(index + 1).forEach { second ->
                val overlaps = first.topMinute < second.topMinute + second.durationMinutes &&
                    second.topMinute < first.topMinute + first.durationMinutes
                if (overlaps) assertTrue(first.lane != second.lane)
            }
        }
    }
}
