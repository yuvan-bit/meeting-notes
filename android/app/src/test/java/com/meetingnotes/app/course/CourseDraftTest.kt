package com.meetingnotes.app.course

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class CourseDraftTest {
    private val existing = Semester(
        version = 1,
        monday = "2026-12-21",
        weeks = 4,
        rows = listOf(Lesson("高等数学", "2026-12-21", "08:00", "09:40", "A101", "张老师", 1)),
    )

    private fun input(
        title: String = "线性代数",
        weekday: Int = 3,
        start: String = "10:00",
        end: String = "11:40",
        firstWeek: String = "1",
        lastWeek: String = "3",
        monday: String = "2026-12-21",
        weeks: String = "3",
    ) = NewCourseInput(
        title = title, weekday = weekday, start = start, end = end,
        firstWeek = firstWeek, lastWeek = lastWeek, location = "B202", teacher = "李老师",
        monday = monday, weeks = weeks,
    )

    @Test fun addsWeeklyLessonsInsideExistingTermAndRoundTrips() {
        val result = CourseDraft.addCourse(existing, input())
        assertEquals(4, result.rows.size)
        assertEquals(existing.monday, result.monday)
        assertEquals(existing.weeks, result.weeks)
        assertEquals(1, result.version)
        val added = result.rows.filter { it.title == "线性代数" }
        assertEquals(listOf("2026-12-23", "2026-12-30", "2027-01-06"), added.map { it.date })
        assertEquals(listOf(1, 2, 3), added.map { it.week })
        assertTrue(added.all { it.start == "10:00" && it.end == "11:40" && it.location == "B202" && it.teacher == "李老师" })
        assertEquals(result, Semester.read(Json.encodeToString(result).byteInputStream()))
    }

    @Test fun addingOverlappingWeeksOnlyAddsMissingLessonsAndRejectsFullDuplicates() {
        val first = CourseDraft.addCourse(existing, input(firstWeek = "1", lastWeek = "2"))
        val second = CourseDraft.addCourse(first, input(firstWeek = "2", lastWeek = "3"))
        assertEquals(3, second.rows.count { it.title == "线性代数" })
        val failure = assertThrows(IllegalArgumentException::class.java) {
            CourseDraft.addCourse(second, input(firstWeek = "1", lastWeek = "3"))
        }
        assertTrue(failure.message!!.contains("已存在相同"))
    }

    @Test fun createsFirstSemesterWhenNoTermExists() {
        val result = CourseDraft.addCourse(null, input(weekday = 5, firstWeek = "1", lastWeek = "2"))
        assertEquals(2, result.rows.size)
        assertEquals("2026-12-21", result.monday)
        assertEquals(3, result.weeks)
        assertEquals(2, result.version)
        assertEquals(listOf("2026-12-25", "2027-01-01"), result.rows.map { it.date })
        assertEquals(result, Semester.read(Json.encodeToString(result).byteInputStream()))
    }

    @Test fun rejectsInvalidCourseFields() {
        val cases = listOf(
            input(title = "   "),
            input(weekday = 0),
            input(weekday = 8),
            input(start = "8:00"),
            input(end = "25:00"),
            input(start = "10:00", end = "10:00"),
            input(start = "11:00", end = "10:00"),
            input(firstWeek = "0"),
            input(firstWeek = "4"),
            input(firstWeek = "3", lastWeek = "2"),
            input(firstWeek = "x"),
            input(title = "课".repeat(201)),
        )
        for (case in cases) {
            assertThrows(IllegalArgumentException::class.java) { CourseDraft.addCourse(existing, case) }
        }
    }

    @Test fun validatesNewSemesterDatesAndWeeks() {
        assertThrows(IllegalArgumentException::class.java) {
            CourseDraft.addCourse(null, input(monday = "2026-12-22"))
        }
        assertThrows(IllegalArgumentException::class.java) {
            CourseDraft.addCourse(null, input(monday = "not-a-date"))
        }
        assertThrows(IllegalArgumentException::class.java) {
            CourseDraft.addCourse(null, input(weeks = "0", lastWeek = "1"))
        }
        assertThrows(IllegalArgumentException::class.java) {
            CourseDraft.addCourse(null, input(weeks = "54"))
        }
        assertThrows(IllegalArgumentException::class.java) {
            CourseDraft.addCourse(null, input(weeks = "3", lastWeek = "4"))
        }
    }

    @Test fun defaultMondayUsesCurrentWeeksMonday() {
        assertEquals("2026-12-21", CourseDraft.defaultMonday(java.time.LocalDate.parse("2026-12-21")))
        assertEquals("2026-12-21", CourseDraft.defaultMonday(java.time.LocalDate.parse("2026-12-27")))
    }
}
