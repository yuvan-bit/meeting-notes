package com.meetingnotes.app.course

import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class AcademicIcsTest {
    private val monday = LocalDate.of(2026, 12, 28)
    private fun parse(content: String) = parseAcademicIcs(
        "\uFEFFBEGIN:VCALENDAR\r\nVERSION:2.0\r\n" + content + "\r\nEND:VCALENDAR\r\n", monday, 6
    )
    private fun event(extra: String = "") = "BEGIN:VEVENT\nSUMMARY:英语\n" +
        "DTSTART:20261228T000000Z\nDTEND:20261228T014000Z\n" + extra + "\nEND:VEVENT"

    @Test fun preservesDesktopExportAndSortsWithoutDuplicates() {
        val exported = """BEGIN:VTIMEZONE
            |TZID:Asia/Shanghai
            |BEGIN:STANDARD
            |DTSTART:19910915T020000
            |END:STANDARD
            |END:VTIMEZONE
            |BEGIN:VEVENT
            |UID:example@meeting-notes.local
            |DTSTART;TZID=Asia/Shanghai:20270104T101000
            |DTEND;TZID=Asia/Shanghai:20270104T115000
            |SUMMARY:计算机
            | 组成原理
            |LOCATION:A\,B\;C
            |DESCRIPTION:第 2 周 · 陈老师
            |BEGIN:VALARM
            |DESCRIPTION:课堂
            |END:VALARM
            |END:VEVENT""".trimMargin().replace("\n", "\r\n")
        val term = parse(exported + "\n" + event() + "\n" + event())
        assertEquals(listOf(
            Lesson("英语", "2026-12-28", "08:00", "09:40", "", "", 1),
            Lesson("计算机组成原理", "2027-01-04", "10:10", "11:50", "A,B;C", "陈老师", 2)
        ), term.rows)
    }

    @Test fun weeklyRepeatsRespectExclusionsAndOriginalCount() {
        val recurring = event("RRULE:FREQ=WEEKLY;INTERVAL=2;COUNT=4;BYDAY=MO\nEXDATE:20270111T000000Z")
            .replace("20261228", "20261214")
        assertEquals(listOf(1, 5), parse(recurring).rows.map { it.week })
        assertEquals(2, parse(event("RRULE:FREQ=WEEKLY;UNTIL=20270104T000000Z")).rows.size)
        assertEquals(6, parse(event("RRULE:FREQ=WEEKLY")).rows.size)
    }

    @Test fun refusesPartialResultsAndUnsupportedDates() {
        for (broken in listOf(
            event("RRULE:FREQ=MONTHLY"), event("RRULE:FREQ=WEEKLY;BYDAY=MO,WE"),
            event("RECURRENCE-ID:20261228T000000Z"), event().replace("20261228T000000Z", "20261228"),
            event().replace("20261228T014000Z", "20261229T014000Z"), event().replace("20261228", "20261232"),
            event().removeSuffix("END:VEVENT")
        )) assertThrows(IllegalArgumentException::class.java) { parse(event() + "\n" + broken) }
        assertThrows(IllegalArgumentException::class.java) { parse(event("STATUS:CANCELLED")) }
        assertThrows(IllegalArgumentException::class.java) { parse(event().replace("20261228", "20261227")) }
    }
}
