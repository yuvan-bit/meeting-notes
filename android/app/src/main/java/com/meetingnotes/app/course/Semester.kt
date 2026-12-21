package com.meetingnotes.app.course

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.temporal.ChronoUnit

@Serializable
internal data class Lesson(
    val title: String, val date: String, val start: String, val end: String,
    val location: String, val teacher: String, val week: Int,
    val periodStart: Int? = null, val periodEnd: Int? = null,
)

private val lessonClock = Regex("([01][0-9]|2[0-3]):[0-5][0-9]")

internal val Lesson.hasClockTime: Boolean
    get() = lessonClock.matches(start) && lessonClock.matches(end) && start < end

/** Resolve only section-based lessons, so later school schedule edits cannot leave cached times. */
internal fun Lesson.resolvedFor(periods: List<SchoolPeriod>): Lesson {
    if (start.isNotEmpty() || end.isNotEmpty()) return this
    val first = periodStart ?: return this
    val last = periodEnd ?: return this
    if (first !in 1..30 || last !in first..30 || last > periods.size) return this
    val selected = periods.subList(first - 1, last)
    if (selected.any { !lessonClock.matches(it.start) || !lessonClock.matches(it.end) || it.start >= it.end } ||
        selected.zipWithNext().any { (a, b) -> a.end > b.start }) return this
    return copy(start = selected.first().start, end = selected.last().end)
}

@Serializable
internal data class SchoolPeriod(val start: String, val end: String)

@Serializable
internal data class Semester(
    val version: Int, val monday: String, val weeks: Int, val rows: List<Lesson>,
    val periods: List<SchoolPeriod> = emptyList(),
) {
    fun weekAt(date: LocalDate): Int = (ChronoUnit.WEEKS.between(LocalDate.parse(monday), date) + 1)
        .coerceIn(1L, weeks.toLong()).toInt()

    companion object {
        private const val MAX_BYTES = 2 * 1024 * 1024

        fun readBytes(input: InputStream): ByteArray {
            val buffer = ByteArrayOutputStream()
            val part = ByteArray(8192)
            while (true) {
                val n = input.read(part)
                if (n < 0) break
                require(buffer.size() + n <= MAX_BYTES) { "课表超过 2 MiB" }
                buffer.write(part, 0, n)
            }
            return buffer.toByteArray()
        }

        fun read(input: InputStream): Semester {
            val text = readBytes(input).decodeToString(throwOnInvalidSequence = true).removePrefix("\uFEFF")
            val term = Json.decodeFromString<Semester>(text)
            require(term.version in 1..2 && term.weeks in 1..53 && term.rows.size in 1..5000)
            val first = LocalDate.parse(term.monday)
            require(term.monday.length == 10 && first.dayOfWeek == DayOfWeek.MONDAY)
            var previousPeriodEnd = ""
            for (period in term.periods) {
                require(lessonClock.matches(period.start) && lessonClock.matches(period.end) && period.start < period.end) {
                    "学校作息须使用有效的起止时间"
                }
                require(period.start >= previousPeriodEnd) { "学校作息不能重叠或倒序" }
                previousPeriodEnd = period.end
            }
            val seen = hashSetOf<Lesson>()
            for (row in term.rows) {
                require(row.title.isNotBlank() && seen.add(row))
                require(listOf(row.title, row.location, row.teacher).all { value ->
                    value.length <= 512 && value.none { it.isISOControl() }
                })
                require(row.week in 1..term.weeks && row.date.length == 10)
                val days = ChronoUnit.DAYS.between(first, LocalDate.parse(row.date))
                require(days >= 0 && days / 7 + 1 == row.week.toLong())
                val hasSections = row.periodStart != null || row.periodEnd != null
                require(!hasSections || row.periodStart != null && row.periodEnd != null &&
                    row.periodStart in 1..30 && row.periodEnd in row.periodStart..30) { "课程节次范围应为 1 至 30 节" }
                if (term.version == 1) require(!hasSections && row.hasClockTime)
                else require(row.hasClockTime || row.start.isEmpty() && row.end.isEmpty() && hasSections) {
                    "课程须填写有效起止时间或节次" }
            }
            return term.copy(rows = term.rows.sortedWith(compareBy({ it.date },
                { it.resolvedFor(term.periods).start.ifEmpty { "~" + (it.periodStart ?: 31).toString().padStart(2, '0') } },
                { it.title })))
        }
    }
}
