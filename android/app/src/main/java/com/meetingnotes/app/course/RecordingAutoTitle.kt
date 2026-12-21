package com.meetingnotes.app.course

import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Deterministic display names for recordings the user did not name themselves.
 * A recording that starts inside a timetable lesson becomes "date time course";
 * when no lesson matches only "date time" is used. Pure functions only: callers
 * persist the returned title and decide whether the server needs to be told.
 */
internal object RecordingAutoTitle {
    private const val LEGACY_PREFIX = "未命名录音"
    private const val MAX_TITLE_CODE_POINTS = 200
    private const val TIMESTAMP_CODE_POINTS = 16 // yyyy-MM-dd HH:mm
    private const val MAX_COURSE_CODE_POINTS = MAX_TITLE_CODE_POINTS - TIMESTAMP_CODE_POINTS - 1
    private val formatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm", Locale.ROOT)
    private val autoFormat = Regex("""^[0-9]{4}-[0-9]{2}-[0-9]{2} [0-9]{2}:[0-9]{2}(?: \S(?:.*\S)?)?$""")

    /** Titles produced before automatic naming existed, or an empty title field. */
    fun isLegacyUntitled(title: String): Boolean {
        val trimmed = title.trim()
        return trimmed.isEmpty() || trimmed.startsWith(LEGACY_PREFIX)
    }

    fun isAutoFormat(title: String): Boolean =
        title.length <= MAX_TITLE_CODE_POINTS && title.none { it.isISOControl() } && autoFormat.matches(title)

    /** True only for names this feature owns; user-entered titles are never rewritten. */
    fun isManaged(title: String, titleAuto: Boolean): Boolean =
        titleAuto || isLegacyUntitled(title) || isAutoFormat(title)

    fun titleFor(startedAtMs: Long, semester: Semester?, timezone: String? = null): String {
        val zone = timezone?.let { runCatching { ZoneId.of(it) }.getOrNull() } ?: ZoneId.systemDefault()
        val local = Instant.ofEpochMilli(startedAtMs).atZone(zone)
        val timestamp = formatter.format(local)
        val course = semester?.let { matchCourse(it, local.toLocalDate(), local.toLocalTime()) }
        val label = fitCourse(course) ?: return timestamp
        return "$timestamp $label"
    }

    internal fun matchCourse(semester: Semester, date: LocalDate, time: LocalTime): String? {
        val clockTime = time.withSecond(0).withNano(0)
        val matches = semester.rows.asSequence()
            .filter { it.date == date.toString() }
            .map { it.resolvedFor(semester.periods) }
            .filter { it.hasClockTime }
            .mapNotNull { row ->
                val start = runCatching { LocalTime.parse(row.start) }.getOrNull() ?: return@mapNotNull null
                val end = runCatching { LocalTime.parse(row.end) }.getOrNull() ?: return@mapNotNull null
                if (!clockTime.isBefore(start) && clockTime.isBefore(end)) {
                    row.title.trim().takeIf { it.isNotEmpty() }?.let { course -> start to course }
                } else {
                    null
                }
            }
            .toList()
        return matches.minWithOrNull(compareBy({ it.first }, { it.second }))?.second
    }

    private fun fitCourse(course: String?): String? {
        val normalized = course?.trim().orEmpty()
        if (normalized.isEmpty()) return null
        val count = normalized.codePointCount(0, normalized.length)
        if (count <= MAX_COURSE_CODE_POINTS) return normalized
        return normalized.substring(0, normalized.offsetByCodePoints(0, MAX_COURSE_CODE_POINTS)).trimEnd()
            .ifEmpty { null }
    }
}
