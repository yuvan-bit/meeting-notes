package com.meetingnotes.app.course

import org.junit.Assert.*
import org.junit.Test
import java.nio.charset.Charset

class AcademicImportTest {
    private val table = "课程,星期,周次,开始,结束,地点\n高数,周一,1-16,08:00,09:40,A101\n物理,周二,1-16单周,10:00,11:40,B102"
    @Test fun semesterFromChineseExports() {
        for (format in listOf("UTF-8", "UTF-16", "GB18030")) {
            val term = importAcademic(table.toByteArray(Charset.forName(format)), "2026-09-07", "18", "")
            assertEquals(24, term.rows.size)
            assertEquals("高数", term.rows.first().title)
            assertEquals("2026-12-21", term.rows.last().date)
            assertTrue(term.previewNote().contains("有课 16 周"))
        }
    }
    @Test fun calendarThroughFileImport() {
        val text = "BEGIN:VCALENDAR\nBEGIN:VEVENT\nSUMMARY:实验\nDTSTART:20260907T100000\nDTEND:20260907T114000\nEND:VEVENT\nEND:VCALENDAR"
        val term = importAcademic(text.encodeToByteArray(), "2026-09-07", "18", "")
        assertEquals(1, term.rows.size)
        assertTrue(term.previewNote().contains("仅发现一周"))
    }
    @Test fun pastedTableWithTrailingEmptyColumnAndClash() {
        val tsv = (table.replace("周二", "周一").replace("10:00", "09:25").removeSuffix("B102")).replace(',', '\t')
        val term = importAcademic(tsv.encodeToByteArray(), "2026-09-07", "18", "")
        assertTrue(term.previewNote().contains("时间重叠"))
    }
    @Test fun rejectIncompleteDataAndLinks() {
        for (value in listOf("", "https://example.org/", "<html>教务</html>", table + "\n未完成一行")) {
            assertThrows(IllegalArgumentException::class.java) { importAcademic(value.encodeToByteArray(), "2026-09-07", "18", "") }
        }
        assertThrows(IllegalArgumentException::class.java) { importAcademic(table.encodeToByteArray(), "2026-09-08", "18", "") }
        assertThrows(IllegalArgumentException::class.java) { importAcademic(table.encodeToByteArray(), "2026-09-07", "8", "") }
    }
}
