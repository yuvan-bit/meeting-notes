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
)

@Serializable
internal data class Semester(
    val version: Int, val monday: String, val weeks: Int, val rows: List<Lesson>,
) {
    fun weekAt(date: LocalDate): Int = (ChronoUnit.WEEKS.between(LocalDate.parse(monday), date) + 1)
        .coerceIn(1L, weeks.toLong()).toInt()

    companion object {
        private val clock = Regex("([01][0-9]|2[0-3]):[0-5][0-9]")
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
            require(term.version == 1 && term.weeks in 1..53 && term.rows.size in 1..5000)
            val first = LocalDate.parse(term.monday)
            require(term.monday.length == 10 && first.dayOfWeek == DayOfWeek.MONDAY)
            val seen = hashSetOf<Lesson>()
            for (row in term.rows) {
                require(row.title.isNotBlank() && seen.add(row))
                require(listOf(row.title, row.location, row.teacher).all { value ->
                    value.length <= 512 && value.none { it.isISOControl() }
                })
                require(row.week in 1..term.weeks && row.date.length == 10)
                val days = ChronoUnit.DAYS.between(first, LocalDate.parse(row.date))
                require(days >= 0 && days / 7 + 1 == row.week.toLong())
                require(clock.matches(row.start) && clock.matches(row.end) && row.start < row.end)
            }
            return term.copy(rows = term.rows.sortedWith(compareBy({ it.date }, { it.start }, { it.title })))
        }
    }
}
