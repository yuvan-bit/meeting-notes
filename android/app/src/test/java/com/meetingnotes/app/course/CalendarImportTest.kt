package com.meetingnotes.app.course

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test
import java.time.Instant
import java.time.LocalDate

class CalendarImportTest {
    private val monday = LocalDate.parse("2026-12-28")

    private fun lesson(start: String, minutes: Long = 60, name: String = "高数", place: String = "A101"): Lesson? {
        val begin = Instant.parse(start).toEpochMilli()
        return calendarLesson(monday, 2, begin, begin + minutes * 60_000, name, place)
    }

    @Test fun includesOnlySemesterDatesInShanghai() {
        assertNull(lesson("2026-12-27T14:00:00Z"))
        assertEquals(Lesson("高数", "2026-12-28", "00:00", "01:00", "A101", "", 1), lesson("2026-12-27T16:00:00Z"))
        assertEquals(1, lesson("2027-01-03T12:00:00Z")?.week)
        assertEquals(2, lesson("2027-01-03T16:00:00Z")?.week)
        assertEquals(2, lesson("2027-01-10T14:00:00Z")?.week)
        assertNull(lesson("2027-01-10T16:00:00Z"))
    }

    @Test fun skipsInvalidOrOvernightSlots() {
        assertNull(lesson("2027-01-02T15:30:00Z"))
        assertNull(lesson("2027-01-02T00:00:00Z", minutes = -5))
        assertNull(lesson("2027-01-02T00:00:00Z", minutes = 0))
        assertNull(lesson("2027-01-02T00:00:00Z", name = " \t\n"))
    }

    @Test fun cleansFieldsForLocalStorage() {
        val row = requireNotNull(lesson("2027-01-04T00:00:00Z", name = " 高数\n实验 ", place = "A\t101"))
        assertEquals(Lesson("高数 实验", "2027-01-04", "08:00", "09:00", "A 101", "", 2), row)
        val term = Semester(1, monday.toString(), 2, listOf(row))
        assertEquals(term, Semester.read(Json.encodeToString(term).byteInputStream()))
    }

    @Test fun refusesOversizeFieldsBeforeCommittingPreview() {
        assertThrows(IllegalArgumentException::class.java) { lesson("2027-01-02T00:00:00Z", name = "课".repeat(513)) }
        assertThrows(IllegalArgumentException::class.java) { lesson("2027-01-02T00:00:00Z", place = "室".repeat(513)) }
    }
}
