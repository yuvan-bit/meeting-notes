package com.meetingnotes.app.course

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.time.LocalDate

class AcademicKingosoftTest {
    private fun snapshot(cells: String, extra: String = "") =
        """{"state":"ready","cells":[$cells],"skipped":0,"truncated":false$extra}"""

    @Test fun parsesKingosoftGridIntoImportableSemester() {
        val raw = snapshot(
            """{"day":1,"section":"1-2","text":"高等数学A\n示例教师\n1-16[1-2]\n南教101","title":""},""" +
            """{"day":3,"section":"3-4","text":"程序设计基础\n教师乙\n1-8,10-16[3-4]\n实验楼302\n大学英语\n教师丙\n1-8(单)[3-4]\n北教201","title":""}""",
        )
        val table = parseKingosoftSnapshot(raw)
        val rows = splitAcademicText(table.csv)
        assertEquals(listOf("课程", "星期", "周次", "节次", "地点", "教师"), rows[0])
        assertEquals(4, rows.size)
        assertEquals(listOf("高等数学A", "周一", "1-16", "1-2", "南教101", "示例教师"), rows[1])
        assertEquals(listOf("程序设计基础", "周三", "1-8,10-16", "3-4", "实验楼302", "教师乙"), rows[2])
        assertEquals(listOf("大学英语", "周三", "1-8单周", "3-4", "北教201", "教师丙"), rows[3])
        assertTrue(table.warnings.isEmpty())

        val semester = importAcademic(table.csv.toByteArray(), "2026-09-07", "18", "")
        assertEquals(16 + 15 + 4, semester.rows.size)
        assertTrue(semester.rows.any { it.title == "大学英语" && it.week == 1 && it.date == "2026-09-09" })
        assertFalse(semester.rows.any { it.title == "大学英语" && it.week == 2 })
        assertTrue(semester.rows.any { it.title == "程序设计基础" && it.week == 10 })
        assertTrue(semester.rows.any { it.title == "高等数学A" && it.week == 16 && it.date == "2026-12-21" })
    }

    @Test fun normalizesWeekSpecsWithParityAndFullwidthMarks() {
        assertEquals("1-16", normalizeKingosoftWeeks("1-16"))
        assertEquals("1-8,10-16", normalizeKingosoftWeeks("1－8，10-16"))
        assertEquals("1-8单周,10-16双周", normalizeKingosoftWeeks("1-8（单）,10-16(双)"))
        assertEquals("1-8单周,9双周,10", normalizeKingosoftWeeks("1-8单周、9双、10周"))
        assertEquals("5单周", normalizeKingosoftWeeks("第5周(单)"))
        assertEquals(null, normalizeKingosoftWeeks("1-99"))
        assertEquals(null, normalizeKingosoftWeeks("10-8"))
        assertEquals(null, normalizeKingosoftWeeks("abc"))
    }

    @Test fun parsesInlineCourseNameAndHoverTitleFallback() {
        val raw = snapshot(
            """{"day":5,"section":"7-8","text":"形势与政策7-9[7-8节]","title":""},""" +
            """{"day":2,"section":"","text":"数据结构\n王老师\n1-16[1-2]\n信息楼401","title":""},""" +
            """{"day":4,"section":"5-6","text":"","title":"人工智能导论\n赵老师\n2-16[5-6]\n工学楼203"}""",
        )
        val rows = splitAcademicText(parseKingosoftSnapshot(raw).csv)
        assertEquals(listOf("形势与政策", "周五", "7-9", "7-8", "", ""), rows[1])
        assertEquals(listOf("数据结构", "周二", "1-16", "1-2", "信息楼401", "王老师"), rows[2])
        assertEquals(listOf("人工智能导论", "周四", "2-16", "5-6", "工学楼203", "赵老师"), rows[3])
    }

    @Test fun parsesBracketFirstWeeksAndSingleSectionVariants() {
        val raw = snapshot(
            """{"day":1,"section":"5","text":"体育\n教师G\n[1-8周]5节\n操场","title":""},""" +
            """{"day":2,"section":"3-4","text":"选修\n教师H\n1-8,10-16[3-4]\nB201","title":""}""",
        )
        val rows = splitAcademicText(parseKingosoftSnapshot(raw).csv)
        assertEquals(listOf("体育", "周一", "1-8", "5", "操场", "教师G"), rows[1])
        assertEquals(listOf("选修", "周二", "1-8,10-16", "3-4", "B201", "教师H"), rows[2])
    }

    @Test fun parsesSingleLineHoverTitleWithSpaces() {
        val raw = snapshot(
            """{"day":4,"section":"7-8","text":"","title":"人工智能导论 赵老师 2-16[7-8] 工学楼203"}""",
        )
        val rows = splitAcademicText(parseKingosoftSnapshot(raw).csv)
        assertEquals(listOf("人工智能导论", "周四", "2-16", "7-8", "工学楼203", "赵老师"), rows[1])
    }

    @Test fun warnsAboutSkippedCellsMissingFieldsAndTruncation() {
        val raw = snapshot(
            """{"day":1,"section":"1-2","text":"无周次备注","title":""},""" +
            """{"day":1,"section":"1-2","text":"坏了\n教师\n[99-100周]1-2节\nA101","title":""},""" +
            """{"day":6,"section":"3-4","text":"无地点课程\n教师A\n1-8[3-4]","title":""},""" +
            """{"day":4,"section":"5-6","text":"无教师课程\n1-8[5-6]\nA102","title":""}""",
            ""","skipped":1,"truncated":true""",
        )
        val result = parseKingosoftSnapshot(raw)
        val rows = splitAcademicText(result.csv)
        assertEquals(3, rows.size)
        assertEquals(listOf("无地点课程", "周六", "1-8", "3-4", "", "教师A"), rows[1])
        assertEquals(listOf("无教师课程", "周四", "1-8", "5-6", "A102", ""), rows[2])
        assertTrue(result.warnings.any { it.contains("未识别到周次") })
        assertTrue(result.warnings.any { it.contains("周次无法识别") })
        assertTrue(result.warnings.any { it.contains("缺少地点") })
        assertTrue(result.warnings.any { it.contains("缺少教师") })
        assertTrue(result.warnings.any { it.contains("仅读取前 400") })
    }

    @Test fun emptyMalformedAndScriptErrorSnapshotsHaveDistinctHints() {
        val cases = listOf(
            """{"state":"empty","cells":[]}""" to "学期课表",
            """{"state":"script_error","errorPhase":"scan_table","errorName":"TypeError"}""" to "异常",
            """{"state":"unknown","cells":[]}""" to "格式",
            "null" to "未返回",
            "" to "未返回",
            "{} broken" to "格式",
        )
        for ((raw, hint) in cases) {
            try {
                parseKingosoftSnapshot(raw)
                fail("Invalid snapshot accepted: $raw")
            } catch (e: IllegalArgumentException) {
                assertTrue("${e.message} should contain $hint", e.message.orEmpty().contains(hint))
            }
        }
    }

    @Test fun rejectsOversizedOrOutOfRangeCells() {
        val tooMany = (1..401).joinToString(",") { """{"day":1,"text":"1-16[1-2]"}""" }
        try {
            decodeKingosoftSnapshot("""{"state":"ready","cells":[$tooMany]}""")
            fail("Oversized snapshot accepted")
        } catch (e: IllegalArgumentException) {
            assertTrue(e.message.orEmpty().contains("过长"))
        }
        try {
            decodeKingosoftSnapshot("""{"state":"ready","cells":[{"day":8,"text":"x"}]}""")
            fail("Out-of-range day accepted")
        } catch (e: IllegalArgumentException) {
            assertTrue(e.message.orEmpty().contains("格式"))
        }
    }

    @Test fun parsedSemesterKeepsSessionTeacherAndLocation() {
        val csv = parseKingosoftSnapshot(snapshot(
            """{"day":2,"section":"1-2","text":"大学物理\n刘老师\n1-2[1-2]\n实验楼B203","title":""}""",
        )).csv
        val semester = importAcademic(csv.toByteArray(), LocalDate.of(2026, 9, 7).toString(), "2", "")
        assertEquals(2, semester.rows.size)
        val first = semester.rows.first()
        assertEquals("大学物理", first.title)
        assertEquals("实验楼B203", first.location)
        assertEquals("刘老师", first.teacher)
        assertEquals("2026-09-08", first.date)
        assertEquals(1, first.periodStart)
        assertEquals(2, first.periodEnd)
    }
}
