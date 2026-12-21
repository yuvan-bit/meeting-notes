package com.meetingnotes.app.course

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.temporal.TemporalAdjusters

internal data class NewCourseInput(
    val title: String,
    val weekday: Int, // 1 = Monday .. 7 = Sunday (java.time.DayOfWeek.value)
    val start: String,
    val end: String,
    val firstWeek: String,
    val lastWeek: String,
    val location: String = "",
    val teacher: String = "",
    val monday: String = "",
    val weeks: String = "",
)

/** Pure expansion of one manually entered course into dated timetable lessons. */
internal object CourseDraft {
    private val clock = Regex("([01][0-9]|2[0-3]):[0-5][0-9]")
    private const val MAX_LESSONS = 5000

    fun defaultMonday(today: LocalDate): String =
        today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY)).toString()

    fun addCourse(existing: Semester?, input: NewCourseInput): Semester {
        val title = input.title.trim()
        require(title.isNotEmpty()) { "请填写课程名称" }
        require(title.codePointCount(0, title.length) <= 200) { "课程名称不能超过 200 个字符" }
        require(title.none { it.isISOControl() }) { "课程名称不能包含控制字符" }
        val location = input.location.trim()
        require(location.codePointCount(0, location.length) <= 200 && location.none { it.isISOControl() }) {
            "上课地点不能超过 200 个字符"
        }
        val teacher = input.teacher.trim()
        require(teacher.codePointCount(0, teacher.length) <= 100 && teacher.none { it.isISOControl() }) {
            "任课教师不能超过 100 个字符"
        }
        require(input.weekday in 1..7) { "请选择上课星期" }
        val start = input.start.trim()
        val end = input.end.trim()
        require(clock.matches(start) && clock.matches(end) && start < end) {
            "请填写有效起止时间（例如 08:00 和 09:40）"
        }

        val monday: LocalDate
        val totalWeeks: Int
        if (existing != null) {
            monday = LocalDate.parse(existing.monday)
            totalWeeks = existing.weeks
        } else {
            monday = try {
                LocalDate.parse(input.monday.trim())
            } catch (_: RuntimeException) {
                throw IllegalArgumentException("请填写有效的开学第一周周一（YYYY-MM-DD）")
            }
            require(monday.dayOfWeek == DayOfWeek.MONDAY) { "开学第一周周一须为周一（YYYY-MM-DD）" }
            totalWeeks = input.weeks.trim().toIntOrNull()
                ?: throw IllegalArgumentException("教学周数请填写 1 至 53 的整数")
            require(totalWeeks in 1..53) { "教学周数请填写 1 至 53 的整数" }
        }
        val firstWeek = input.firstWeek.trim().toIntOrNull()
            ?: throw IllegalArgumentException("起始周请填写 1 至 $totalWeeks 的整数")
        val lastWeek = input.lastWeek.trim().toIntOrNull()
            ?: throw IllegalArgumentException("结束周请填写 1 至 $totalWeeks 的整数")
        require(firstWeek in 1..totalWeeks && lastWeek in 1..totalWeeks) {
            "周次应在 1 至 $totalWeeks 周内"
        }
        require(firstWeek <= lastWeek) { "起始周不能晚于结束周" }

        val previousRows = existing?.rows.orEmpty()
        val added = (firstWeek..lastWeek).map { week ->
            val date = monday.plusWeeks((week - 1).toLong()).plusDays((input.weekday - 1).toLong())
            Lesson(
                title = title, date = date.toString(), start = start, end = end,
                location = location, teacher = teacher, week = week,
            )
        }
        val known = previousRows.toSet()
        val fresh = added.filterNot { it in known }
        require(fresh.isNotEmpty()) { "所选周次已存在相同的课程" }
        require(previousRows.size + fresh.size <= MAX_LESSONS) { "课表课程数量超过上限" }
        val periods = existing?.periods.orEmpty()
        val combined = (previousRows + fresh)
            .distinct()
            .sortedWith(compareBy(
                { it.date },
                { it.resolvedFor(periods).start.ifEmpty { "~" + (it.periodStart ?: 31).toString().padStart(2, '0') } },
                { it.title },
            ))
        return if (existing != null) {
            existing.copy(version = existing.version, rows = combined, periods = periods)
        } else {
            Semester(version = 2, monday = monday.toString(), weeks = totalWeeks, rows = combined)
        }
    }
}
