package com.meetingnotes.app.course

import java.time.LocalDate
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TimetableImportTest {
    @Test
    fun schoolListImportPlacesOddAndEvenWeeksOnTheCorrectDays() {
        val source = """
            课程名称,上课星期,上课周次,开始时间,结束时间,上课地点,任课教师
            交互工作坊,周六,1-4单周,09:10,10:45,设计楼 A-203,林老师
            城市观察,周日,1-4双周,14:20,15:55,校外实践点,周老师
        """.trimIndent()

        val term = importAcademic(source.encodeToByteArray(), "2026-09-07", "4", "")
        val firstWeek = term.daysForWeek(1)
        val secondWeek = term.daysForWeek(2)
        val saturday = layoutTimetableDay(firstWeek[5].lessons).single()
        val sunday = layoutTimetableDay(secondWeek[6].lessons).single()

        assertEquals(4, term.rows.size)
        assertEquals(LocalDate.parse("2026-09-12"), firstWeek[5].date)
        assertEquals("交互工作坊", saturday.lesson.title)
        assertEquals(550, saturday.topMinute)
        assertEquals(95, saturday.durationMinutes)
        assertEquals("设计楼 A-203", saturday.lesson.location)
        assertEquals("林老师", saturday.lesson.teacher)
        assertTrue(firstWeek[6].lessons.isEmpty())
        assertTrue(secondWeek[5].lessons.isEmpty())
        assertEquals(LocalDate.parse("2026-09-20"), secondWeek[6].date)
        assertEquals("城市观察", sunday.lesson.title)
        assertEquals(860, sunday.topMinute)
        assertEquals(95, sunday.durationMinutes)
        assertEquals("校外实践点", sunday.lesson.location)
    }

    @Test
    fun schoolPeriodImportRetainsConflictsAsSeparateVisibleCards() {
        val source = """
            课程,星期,周次,节次,地点,教师
            原型制作,周三,1-2,1-2,工坊 101,陈老师
            材料实验,周三,1-2,2-3,实验室 B-301,王老师
            设计评议,周三,1-2,4,研讨室 202,张老师
        """.trimIndent()
        val periods = "08:10-08:55\n09:05-09:50\n10:10-10:55\n11:05-11:50"

        val term = importAcademic(source.encodeToByteArray(), "2026-09-07", "2", periods)
        val cards = layoutTimetableDay(term.daysForWeek(2)[2].lessons)

        assertEquals(6, term.rows.size)
        assertEquals(listOf("原型制作", "材料实验", "设计评议"), cards.map { it.lesson.title })
        assertEquals(listOf(490, 545, 665), cards.map { it.topMinute })
        assertEquals(listOf(100, 110, 45), cards.map { it.durationMinutes })
        assertEquals(listOf(2, 2, 1), cards.map { it.laneCount })
        assertTrue(cards[0].lane != cards[1].lane)
        assertEquals(listOf("工坊 101", "实验室 B-301", "研讨室 202"), cards.map { it.lesson.location })
        assertTrue(cards.all { it.lesson.date == "2026-09-16" && it.lesson.week == 2 })
    }

    @Test
    fun savedAndReopenedImportProducesTheSameWeeklyGrid() {
        val source = """
            课程,星期,周次,开始,结束,地点,教师
            空间叙事,周一,1-3,08:25,10:00,艺术楼 401,吴老师
            视觉研究,周一,1-3,09:15,10:40,艺术楼 402,刘老师
            周末研习,周日,2,18:30,20:05,开放工作室,何老师
        """.trimIndent()
        val imported = importAcademic(source.encodeToByteArray(), "2026-12-28", "3", "")

        val reopened = Semester.read(Json.encodeToString(imported).byteInputStream())

        assertEquals(imported, reopened)
        assertEquals(3, reopened.weeks)
        assertEquals(LocalDate.parse("2027-01-10"), reopened.daysForWeek(2).last().date)
        for (week in 1..reopened.weeks) {
            val before = imported.daysForWeek(week)
            val after = reopened.daysForWeek(week)
            assertEquals(before, after)
            assertEquals(timetableRange(before.flatMap { it.lessons }), timetableRange(after.flatMap { it.lessons }))
            before.zip(after).forEach { (originalDay, reopenedDay) ->
                assertEquals(layoutTimetableDay(originalDay.lessons), layoutTimetableDay(reopenedDay.lessons))
            }
        }
    }
}
