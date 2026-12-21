package com.meetingnotes.app.course

import java.time.LocalDate

internal data class SemesterDay(val date: LocalDate, val lessons: List<Lesson>)

/** Returns the teaching week containing [date], or null when it falls outside this term. */
internal fun Semester.weekContaining(date: LocalDate): Int? {
    val first = LocalDate.parse(monday)
    val dayOffset = java.time.temporal.ChronoUnit.DAYS.between(first, date)
    if (dayOffset < 0 || dayOffset >= weeks.toLong() * 7L) return null
    return (dayOffset / 7L + 1L).toInt()
}

internal fun Semester.daysForWeek(week: Int): List<SemesterDay> {
    require(week in 1..weeks)
    val firstDay = LocalDate.parse(monday).plusWeeks((week - 1).toLong())
    val lessonsByDate = rows.asSequence()
        .filter { it.week == week }
        .groupBy { it.date }
    return (0..6).map { offset ->
        val date = firstDay.plusDays(offset.toLong())
        val resolved = lessonsByDate[date.toString()].orEmpty().map { it.resolvedFor(periods) }
        val order = if (resolved.all { it.hasClockTime })
            compareBy<Lesson>({ it.start }, { it.periodStart ?: Int.MAX_VALUE }, { it.title }, { it.location }, { it.teacher })
        else compareBy<Lesson>({ if (it.periodStart != null) 0 else 1 }, { it.periodStart ?: Int.MAX_VALUE },
            { it.start }, { it.title }, { it.location }, { it.teacher })
        SemesterDay(date, resolved.sortedWith(order))
    }
}

internal fun conflictingLessonIndexes(lessons: List<Lesson>): Set<Int> {
    if (lessons.size < 2) return emptySet()
    val conflicts = mutableSetOf<Int>()
    lessons.forEachIndexed { index, first ->
        for (other in index + 1 until lessons.size) {
            val second = lessons[other]
            val overlaps = when {
                first.hasClockTime && second.hasClockTime -> first.start < second.end && second.start < first.end
                first.periodStart != null && second.periodStart != null ->
                    first.periodStart!! <= second.periodEnd!! && second.periodStart!! <= first.periodEnd!!
                else -> false
            }
            if (overlaps) { conflicts += index; conflicts += other }
        }
    }
    return conflicts
}

internal fun weekdayName(date: LocalDate): String = "一二三四五六日"[date.dayOfWeek.value - 1].toString()
