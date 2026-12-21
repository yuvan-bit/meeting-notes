package com.meetingnotes.app.course

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class AdaptiveScheduleTest {
    private val sectionHeader = "课程,星期,周次,节次,地点,教师\n"
    private val sectionRow = Lesson("合成课程", "2026-09-07", "", "", "A101", "示例教师", 1, 1, 2)
    private val periods = listOf(SchoolPeriod("08:10", "08:55"), SchoolPeriod("09:05", "09:50"))
    private fun reopened(term: Semester) = Semester.read(Json.encodeToString(term).byteInputStream())
    private fun term(row: Lesson = sectionRow, version: Int = 2) = Semester(version, "2026-09-07", 18, listOf(row))

    @Test fun sectionOnlyImportNeedsNoSchoolClockTimes() {
        val result = importAcademic((sectionHeader + "合成课程,周一,1-4单周,1-2,A101,示例教师").encodeToByteArray(), "2026-09-07", "18", "")
        assertEquals(2, result.version)
        assertEquals(listOf(1, 3), result.rows.map { it.week })
        assertTrue(result.periods.isEmpty())
        assertTrue(result.rows.all { it.start.isEmpty() && it.end.isEmpty() && it.periodStart == 1 && it.periodEnd == 2 })
    }

    @Test fun sectionOnlyJsonVersionTwoRoundtripsWithoutInventingTimes() {
        val original = term()
        assertEquals(original, reopened(original))
        assertFalse(reopened(original).rows.single().hasClockTime)
        assertEquals("", reopened(original).rows.single().start)
    }

    @Test fun providedSchoolScheduleResolvesWithoutCaching() {
        val result = importAcademic((sectionHeader + "合成课程,周一,1,1-2,A101,示例教师").encodeToByteArray(), "2026-09-07", "18", "08:10-08:55\n09:05-09:50")
        val raw = result.rows.single()
        assertEquals("", raw.start)
        assertEquals("", raw.end)
        assertEquals("08:10", raw.resolvedFor(result.periods).start)
        assertEquals("09:50", raw.resolvedFor(result.periods).end)
        val changed = listOf(SchoolPeriod("08:30", "09:15"), SchoolPeriod("09:25", "10:10"))
        assertEquals("08:30", raw.resolvedFor(changed).start)
        assertEquals("10:10", raw.resolvedFor(changed).end)
        assertEquals(result, reopened(result))
    }

    @Test fun explicitTimesAndSectionsAreBothRetainedAndExplicitTimesWin() {
        val csv = "课程,星期,周次,节次,开始,结束\n合成课程,周一,1,1-2,08:25,10:00"
        val result = importAcademic(csv.encodeToByteArray(), "2026-09-07", "18", "08:10-08:55\n09:05-09:50")
        val raw = result.rows.single()
        assertEquals(1, raw.periodStart)
        assertEquals(2, raw.periodEnd)
        assertEquals("08:25", raw.start)
        assertEquals("10:00", raw.end)
        assertTrue(raw.hasClockTime)
        assertSame(raw, raw.resolvedFor(periods))
        assertEquals(result, reopened(result))
    }

    @Test fun partialAbsentOrInvalidSchedulesKeepSectionsUnresolved() {
        assertSame(sectionRow, sectionRow.resolvedFor(emptyList()))
        assertSame(sectionRow, sectionRow.resolvedFor(periods.take(1)))
        assertSame(sectionRow, sectionRow.resolvedFor(listOf(SchoolPeriod("08:10", "08:55"), SchoolPeriod("08:50", "09:35"))))
        assertSame(sectionRow, sectionRow.resolvedFor(listOf(SchoolPeriod("8:10", "08:55"), periods[1])))
        val invalid = sectionRow.copy(periodStart = 0)
        assertSame(invalid, invalid.resolvedFor(periods))
    }

    @Test fun clockTimeRequiresStrictValidPair() {
        assertTrue(sectionRow.copy(start = "08:00", end = "09:00").hasClockTime)
        for ((start, end) in listOf("" to "", "8:00" to "09:00", "08:60" to "09:00", "09:00" to "09:00", "10:00" to "09:00", "08:00" to "24:00", "" to "09:00")) {
            assertFalse(sectionRow.copy(start = start, end = end).hasClockTime)
        }
        val partial = sectionRow.copy(start = "08:00")
        assertSame(partial, partial.resolvedFor(periods))
    }

    @Test fun legacyVersionOneKeepsStrictClockValidation() {
        val old = term(sectionRow.copy(start = "08:00", end = "09:00", periodStart = null, periodEnd = null), version = 1)
        assertEquals(old, reopened(old))
        assertThrows(IllegalArgumentException::class.java) { reopened(old.copy(rows = listOf(old.rows.single().copy(start = "")))) }
        assertThrows(IllegalArgumentException::class.java) { reopened(term(version = 1)) }
        assertThrows(IllegalArgumentException::class.java) { reopened(term(sectionRow.copy(start = "08:00", end = "09:00"), version = 1)) }
    }

    @Test fun versionTwoRejectsMissingHalfOrInvalidSectionRanges() {
        for ((first, last) in listOf(null to 2, 1 to null, 0 to 2, 1 to 31, 3 to 2, -1 to 2)) {
            assertThrows(IllegalArgumentException::class.java) { reopened(term(sectionRow.copy(periodStart = first, periodEnd = last))) }
        }
        assertThrows(IllegalArgumentException::class.java) { reopened(term(sectionRow.copy(periodStart = null, periodEnd = null))) }
        assertEquals(30, reopened(term(sectionRow.copy(periodStart = 30, periodEnd = 30))).rows.single().periodEnd)
    }

    @Test fun versionTwoDoesNotAcceptInvalidOrPartialClockTimesAlongsideSections() {
        for ((start, end) in listOf("08:00" to "", "" to "09:00", "8:00" to "09:00", "10:00" to "09:00")) {
            assertThrows(IllegalArgumentException::class.java) { reopened(term(sectionRow.copy(start = start, end = end))) }
        }
        assertThrows(IllegalArgumentException::class.java) { reopened(term().copy(version = 3)) }
    }

    @Test fun importerRejectsOutOfRangeOrNoncontinuousSections() {
        for (section in listOf("0", "31", "1-31", "3-2", "1 2", "1、3")) {
            assertThrows(IllegalArgumentException::class.java) {
                importAcademic((sectionHeader + "合成课程,周一,1,$section,A101,示例教师").encodeToByteArray(), "2026-09-07", "18", "")
            }
        }
    }

    @Test fun sectionOverlapPreviewWorksWithoutSchoolClockTimes() {
        val overlap = term().copy(rows = listOf(sectionRow, sectionRow.copy(title = "合成课程乙", periodStart = 2, periodEnd = 3)))
        assertTrue(overlap.previewNote().contains("时间重叠"))
        assertFalse(overlap.copy(rows = listOf(sectionRow, sectionRow.copy(title = "合成课程乙", periodStart = 3, periodEnd = 4))).previewNote().contains("时间重叠"))
        assertFalse(overlap.copy(rows = listOf(sectionRow, sectionRow.copy(title = "合成课程乙", date = "2026-09-08"))).previewNote().contains("时间重叠"))
    }

    @Test fun recognizedSchoolWeekNineDetailsImportAsSections() {
        val parsed = parsePortalCells(listOf(listOf("周四", "1-2", "合成课程\n周数：第9周\n地点：A101\n教师：示例教师")), false)
        val result = importAcademic(parsed.csv.encodeToByteArray(), "2026-09-07", "18", "")
        assertEquals(9, result.rows.single().week)
        assertEquals(1, result.rows.single().periodStart)
        assertEquals(2, result.rows.single().periodEnd)
        assertFalse(result.rows.single().hasClockTime)
    }
}
