package com.meetingnotes.app.course

import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SemesterTest {
    private val row = """{"title":"高数","date":"2026-09-07","start":"08:00","end":"09:40","location":"A101","teacher":"王","week":1}"""
    private fun document(data: String = row) =
        """{"version":1,"monday":"2026-09-07","weeks":18,"rows":[$data]}"""
    private fun parse(text: String) = Semester.read(text.byteInputStream())
    private fun rejects(text: String) = assertTrue(runCatching { parse(text) }.isFailure)

    @Test fun sortsExportAndOpensCurrentWeek() {
        val next = row.replace("09-07", "09-14").replace("1}", "2}")
        val term = parse("\uFEFF" + document("$next,$row"))
        assertEquals(listOf(1, 2), term.rows.map { it.week })
        assertEquals("高数", term.rows.first().title)
        assertEquals(1, term.weekAt(LocalDate.parse("2026-08-25")))
        assertEquals(1, term.weekAt(LocalDate.parse("2026-09-13")))
        assertEquals(2, term.weekAt(LocalDate.parse("2026-09-14")))
        assertEquals(18, term.weekAt(LocalDate.parse("2027-02-01")))
    }

    @Test fun validatesCalendarAndWeek() {
        rejects(document().replace("09-07", "09-08"))
        for (date in listOf("09-06", "09-14", "09-31")) rejects(document(row.replace("09-07", date)))
        rejects(document(row.replace("1}", "0}")))
        rejects(document().replace("18", "54"))
    }

    @Test fun validatesTimesAndRequiredFields() {
        for (start in listOf("8:00", "09:40", "09:41", "24:00", "08:60")) rejects(document(row.replace("08:00", start)))
        rejects(document(row.replace("高数", "  ")))
        rejects(document("$row,$row"))
        rejects(document(""))
        rejects(document().replace("version", "unsupported"))
    }

    @Test fun rejectsMalformedInputAndLimitsSize() {
        rejects(document().dropLast(3))
        rejects(document() + " ".repeat(2 * 1024 * 1024))
        val invalid = document().encodeToByteArray().apply { this[12] = -1 }
        assertTrue(runCatching { Semester.read(invalid.inputStream()) }.isFailure)
    }
}
