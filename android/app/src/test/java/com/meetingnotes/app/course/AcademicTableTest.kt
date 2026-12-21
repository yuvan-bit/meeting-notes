package com.meetingnotes.app.course

import java.time.LocalDate
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class AcademicTableTest {
    private val first = LocalDate.parse("2026-09-07")
    private val header = "课程,星期,周次,开始,结束\n"
    private fun parse(text: String, periods: String = "") = parseAcademicTable(splitAcademicText(text), first, 18, periods)
    private fun rejects(text: String, periods: String = "") = assertThrows(IllegalArgumentException::class.java) { parse(text, periods) }

    @Test fun quotedCsvOddEvenRangesAndRoundtrip() {
        val term = parse("\uFEFF课程名称,星期几,上课周次,开始时间,结束时间,教室,任课教师\r\n" +
            "\"化学,实验\",周日,\"第1-4周（单）,16-18双周\",８：００,9:45,A101,\"甲\"\"乙\"\r\n" +
            "高数,1,1、2,08:00,09:40,,\r\n高数,1,1,08:00,09:40,,")
        assertEquals(listOf(1, 1, 2, 3, 16, 18), term.rows.map { it.week })
        assertEquals(Lesson("化学,实验", "2027-01-10", "08:00", "09:45", "A101", "甲\"乙", 18), term.rows.last())
        assertEquals(term, Semester.read(Json.encodeToString(term).byteInputStream()))
    }

    @Test fun tsvSectionsAndSeparateParityColumn() {
        val text = "课程名\t星期\t周次\t单双周\t上课节次\t上课地点\n" +
            "音乐\t星期天\t每周\t双周\t第１～２节\tA区"
        assertTrue(parse(text).rows.all { !it.hasClockTime && it.periodStart == 1 && it.periodEnd == 2 })
        val partial = parse(text, "08:00-08:45")
        assertTrue(partial.rows.none { it.resolvedFor(partial.periods).hasClockTime })
        rejects(text, "08:00-08:45\n08:40-09:30")
        val result = parse(text, "08:00-08:45\n08:55-09:40")
        assertEquals((2..18 step 2).toList(), result.rows.map { it.week })
        assertEquals(Lesson("音乐", "2026-09-20", "", "", "A区", "", 2, 1, 2), result.rows.first())
        assertEquals("08:00", result.rows.first().resolvedFor(result.periods).start)
        assertEquals("09:40", result.rows.first().resolvedFor(result.periods).end)
    }

    @Test fun fullWidthCommasAndMultipleRanges() {
        val term = parse("课程，星期，周次，开始，结束\n实验，周四，1-3；5、8-9，8:30，09:00")
        assertEquals(listOf(1, 2, 3, 5, 8, 9), term.rows.map { it.week })
    }

    @Test fun invalidRowsRejectEntireTableWithoutEchoingValues() {
        val firstLine = header + "音乐,周一,全周,9:00,10:00\n"
        for (spec in listOf("0", "1-19", "3-2", "1 2", "1-3、", "1双周", "周一", "")) {
            val failure = rejects(firstLine + "示例姓名,周三,$spec,8:00,9:00")
            assertTrue(failure.message!!.contains("第 3 行"))
            assertTrue(!failure.message!!.contains("示例姓名"))
        }
        rejects(firstLine + "美术,周八,1,08:00,09:45")
        rejects(firstLine + "美术,周二,1,09:00,09:00")
        rejects(firstLine + "美术,周二,1,09:00,24:00")
        rejects(firstLine + "\"美术,周二,1,09:00,10:00")
        rejects(firstLine + "美术,周二,1,09:00")
    }

    @Test fun validatesHeadersAndBounds() {
        rejects("课程,课程名,星期,周次,节次\n高数,数学,一,1,1")
        rejects("星期一,星期二,星期三\n高数,数学,化学")
        rejects(header + "字".repeat(513) + ",周三,1,08:00,10:00")
        rejects(header + (1..278).joinToString("\n") { "课程$it,一,全周,08:00,09:00" })
        val rows = splitAcademicText(header + "美术,周二,1,08:00,09:00")
        assertThrows(IllegalArgumentException::class.java) { parseAcademicTable(rows, first.plusDays(1), 18, "") }
        assertThrows(IllegalArgumentException::class.java) { parseAcademicTable(rows, first, 54, "") }
    }
}
