package com.meetingnotes.app.course

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class AcademicPortalClockTest {
    private val details = "合成课程\n周数:1-2周\n地点:A101\n教师:示例"
    private val originalHeader = listOf("课程", "星期", "周次", "节次", "地点", "教师")
    private fun snapshot(cells: List<List<String>>) = Json.encodeToString(PortalSnapshot(
        cells, other = false, pending = false, skipped = 0,
    ))

    @Test fun explicitClockColumnsReachTheImportedLessonWithoutSchoolSchedule() {
        val parsed = parsePortalSnapshot(snapshot(listOf(listOf("周一", "1-2", details, "08:10", "09:50"))))
        val csv = splitAcademicText(parsed.csv)
        assertEquals(originalHeader + listOf("开始", "结束"), csv.first())
        assertEquals(listOf("08:10", "09:50"), csv[1].takeLast(2))
        val term = importAcademic(parsed.csv.encodeToByteArray(), "2026-09-07", "2", "")
        assertEquals(2, term.rows.size)
        for (lesson in term.rows) {
            assertEquals("08:10", lesson.start)
            assertEquals("09:50", lesson.end)
            assertEquals(1, lesson.periodStart)
            assertEquals(2, lesson.periodEnd)
        }
        assertTrue(term.periods.isEmpty())
    }

    @Test fun legacyThreeCellAndClocklessFiveCellSnapshotsKeepTheOriginalCsv() {
        val legacy = parsePortalSnapshot(snapshot(listOf(listOf("周一", "1-2", details))))
        val current = parsePortalSnapshot(snapshot(listOf(listOf("周一", "1-2", details, "", ""))))
        assertEquals(legacy, current)
        assertEquals(originalHeader, splitAcademicText(legacy.csv).first())
        val lesson = importAcademic(legacy.csv.encodeToByteArray(), "2026-09-07", "2", "").rows.first()
        assertEquals("", lesson.start)
        assertEquals("", lesson.end)
        assertEquals(1, lesson.periodStart)
        assertEquals(2, lesson.periodEnd)
    }

    @Test fun mixedRowsDoNotBorrowClockTimesFromAnotherCourse() {
        val parsed = parsePortalCells(listOf(
            listOf("周一", "1-2", details, "08:10", "09:50"),
            listOf("周二", "3-4", details),
        ), false)
        val rows = splitAcademicText(parsed.csv)
        assertEquals(8, rows[2].size)
        assertEquals(listOf("", ""), rows[2].takeLast(2))
        val term = importAcademic(parsed.csv.encodeToByteArray(), "2026-09-07", "2", "")
        assertTrue(term.rows.filter { it.periodStart == 3 }.all { it.start.isEmpty() && it.end.isEmpty() })
    }

    @Test fun labeledFullwidthCourseTimePreservesMetadataAndClock() {
        val parsed = parsePortalCells(listOf(listOf("星期一", "1-2",
            "合成课程\n周数：１－２周\n上课时间：０８：１０－０９：５０\n地点：A101\n教师：示例")), false)
        assertEquals(listOf("合成课程", "周一", "1-2", "1-2", "A101", "示例", "08:10", "09:50"),
            splitAcademicText(parsed.csv)[1])
    }

    @Test fun oneCellWithTwoCoursesKeepsEachExplicitTimeWithItsOwnCourse() {
        val text = "合成甲\n周数:1周\n上课时间:08:10-09:50\n地点:A101\n教师:示例甲\n" +
            "合成乙\n周数:2周\n起止时间:10:10-11:50\n地点:B202\n教师:示例乙"
        val rows = splitAcademicText(parsePortalCells(listOf(listOf("周一", "1-2", text)), false).csv)
        assertEquals(listOf("合成甲", "合成乙"), rows.drop(1).map { it[0] })
        assertEquals(listOf(listOf("08:10", "09:50"), listOf("10:10", "11:50")), rows.drop(1).map { it.takeLast(2) })
    }

    @Test fun clockBeforeWeeksDoesNotBecomePartOfTheCourseTitle() {
        val parsed = parsePortalCells(listOf(listOf("周一", "1-2",
            "合成课程\n上课时间:08:10-09:50\n周数:1-2周\n地点:A101\n教师:示例")), false)
        assertEquals(listOf("合成课程", "周一", "1-2", "1-2", "A101", "示例", "08:10", "09:50"),
            splitAcademicText(parsed.csv)[1])
    }

    @Test fun clocksBeforeWeeksStayWithinEachOfTwoCourseBoundaries() {
        val text = "合成甲\n上课时间:08:10-09:50\n周数:1周\n地点:A101\n教师:示例甲\n" +
            "合成乙\n起止时间:10:10-11:50\n周数:2周\n地点:B202\n教师:示例乙"
        val parsed = parsePortalCells(listOf(listOf("周一", "1-2", text)), false)
        val rows = splitAcademicText(parsed.csv)
        assertEquals(listOf("合成甲", "合成乙"), rows.drop(1).map { it[0] })
        assertEquals(listOf(listOf("08:10", "09:50"), listOf("10:10", "11:50")), rows.drop(1).map { it.takeLast(2) })
        assertEquals(listOf("示例甲", "示例乙"), rows.drop(1).map { it[5] })
        assertFalse(parsed.warnings.any { it.contains("不同的上课时间") })
    }

    @Test fun conflictingExplicitClocksRemainSectionOnlyAndWarnForReview() {
        val parsed = parsePortalCells(listOf(listOf("周一", "1-2",
            details + "\n上课时间:08:20-10:00", "08:10", "09:50")), false)
        assertEquals(originalHeader, splitAcademicText(parsed.csv).first())
        assertTrue(parsed.warnings.any { it.contains("不同的上课时间") })
    }

    @Test fun repeatedIdenticalEvidenceDoesNotCreateAConflict() {
        val parsed = parsePortalCells(listOf(listOf("周一", "1-2",
            details + "\n上课时间:08:10-09:50\n起止时间:08:10-09:50", "08:10", "09:50")), false)
        assertEquals(listOf("08:10", "09:50"), splitAcademicText(parsed.csv)[1].takeLast(2))
        assertFalse(parsed.warnings.any { it.contains("不同的上课时间") })
        assertEquals("示例", splitAcademicText(parsed.csv)[1][5])
    }

    @Test fun unrelatedAndInvalidClockTextNeverBecomesAClassTime() {
        for (suffix in listOf("答疑时间:08:10-09:50", "上课时间:25:10-26:50", "上课时间:09:50-08:10")) {
            val parsed = parsePortalCells(listOf(listOf("周一", "1-2", details + "\n" + suffix)), false)
            assertEquals(suffix, originalHeader, splitAcademicText(parsed.csv).first())
        }
    }

    @Test fun partialMalformedAndOversizedOptionalClockFieldsAreRejected() {
        for (row in listOf(
            listOf("周一", "1-2", details, "08:10"),
            listOf("周一", "1-2", details, "08:10", ""),
            listOf("周一", "1-2", details, "08:10", "8:55"),
            listOf("周一", "1-2", details, "09:50", "08:10"),
            listOf("周一", "1-2", details, "08:10x", "09:50"),
            listOf("周一", "1-2", details, "08:10", "09:50", "unexpected"),
        )) {
            try { parsePortalSnapshot(snapshot(listOf(row))); fail("Malformed clock evidence accepted") }
            catch (_: IllegalArgumentException) { }
        }
    }
}
