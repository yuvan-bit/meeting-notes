package com.meetingnotes.app.course

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.time.DateTimeException
import java.time.DayOfWeek
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.temporal.ChronoUnit

/** Confirmed-data candidates only. Operation IDs, revisions and user confirmation belong elsewhere. */
internal data class SemesterSyncCandidate(val kind: String, val objectId: String, val data: JsonObject)

internal enum class SemesterSyncIssueCode {
    INVALID_VERSION, INVALID_ID, DUPLICATE_ID, ROW_ID_COUNT_MISMATCH,
    REQUIRED, TEXT_TOO_LONG, INVALID_TEXT, INVALID_TIMEZONE, INVALID_DATE,
    INVALID_WEEKS, DATE_WEEK_MISMATCH, INVALID_ROW_COUNT, DUPLICATE_LESSON,
    TOO_MANY_PERIODS, INVALID_PERIOD, INVALID_PERIOD_RANGE, INVALID_CLOCK,
    MISSING_TIME, UNSUPPORTED_CROSS_DAY, INVALID_TIME_RANGE, DST_GAP, DST_OVERLAP,
    DURATION_OUT_OF_RANGE, UTC_OUT_OF_RANGE, PAYLOAD_TOO_LARGE,
}

/** Zero-based rowIndex; null means semester metadata. No source value or private text is attached. */
internal data class SemesterSyncIssue(val rowIndex: Int?, val field: String, val code: SemesterSyncIssueCode)

internal sealed interface SemesterSyncProjectionResult {
    data class Success(val items: List<SemesterSyncCandidate>) : SemesterSyncProjectionResult
    data class Failure(val issues: List<SemesterSyncIssue>) : SemesterSyncProjectionResult
}

/** Pure, all-or-nothing projection. Never resolves section-only clocks from school periods. */
internal object SemesterSyncProjection {
    private val idPattern = Regex("[A-Za-z0-9][A-Za-z0-9._:-]{0,99}")
    private val clockPattern = Regex("([01][0-9]|2[0-3]):[0-5][0-9]")
    private val dayPattern = Regex("[0-9]{4}-[0-9]{2}-[0-9]{2}")
    private const val MAX_DATA_BYTES = 32 * 1024

    fun project(snapshot: SemesterSnapshot): SemesterSyncProjectionResult {
        val issues = mutableListOf<SemesterSyncIssue>()
        fun issue(row: Int?, field: String, code: SemesterSyncIssueCode) {
            issues += SemesterSyncIssue(row, field, code)
        }
        fun text(value: String, maximum: Int, required: Boolean, row: Int?, field: String) {
            if (required && value.isBlank()) issue(row, field, SemesterSyncIssueCode.REQUIRED)
            if (value.codePointCount(0, value.length) > maximum) issue(row, field, SemesterSyncIssueCode.TEXT_TOO_LONG)
            if (value.any { it.isISOControl() }) issue(row, field, SemesterSyncIssueCode.INVALID_TEXT)
        }
        val usedIds = mutableSetOf<String>()
        fun identity(value: String, row: Int?, field: String) {
            if (!idPattern.matches(value)) issue(row, field, SemesterSyncIssueCode.INVALID_ID)
            if (!usedIds.add(value)) issue(row, field, SemesterSyncIssueCode.DUPLICATE_ID)
        }
        fun candidate(kind: String, id: String, data: JsonObject, row: Int?): SemesterSyncCandidate {
            if (data.toString().toByteArray(Charsets.UTF_8).size > MAX_DATA_BYTES) {
                issue(row, "data", SemesterSyncIssueCode.PAYLOAD_TOO_LARGE)
            }
            return SemesterSyncCandidate(kind, id, data)
        }

        val semester = snapshot.semester
        if (snapshot.version != 1 || semester.version !in 1..2) issue(null, "version", SemesterSyncIssueCode.INVALID_VERSION)
        identity(snapshot.semesterId, null, "semesterId")
        if (snapshot.rowIds.size != semester.rows.size) issue(null, "rowIds", SemesterSyncIssueCode.ROW_ID_COUNT_MISMATCH)
        snapshot.rowIds.forEachIndexed { index, ids ->
            identity(ids.courseId, index, "courseId")
            identity(ids.lessonId, index, "lessonId")
        }
        text(snapshot.title, 200, true, null, "title")
        val zone = try {
            if (snapshot.timezone.length !in 1..100 || snapshot.timezone !in ZoneId.getAvailableZoneIds()) null
            else ZoneId.of(snapshot.timezone)
        } catch (_: DateTimeException) {
            null
        }
        if (zone == null) issue(null, "timezone", SemesterSyncIssueCode.INVALID_TIMEZONE)
        val monday = parseDate(semester.monday)
        if (monday == null || monday.dayOfWeek != DayOfWeek.MONDAY) issue(null, "monday", SemesterSyncIssueCode.INVALID_DATE)
        if (semester.weeks !in 1..53) issue(null, "weeks", SemesterSyncIssueCode.INVALID_WEEKS)
        if (semester.rows.size !in 1..5000) issue(null, "rows", SemesterSyncIssueCode.INVALID_ROW_COUNT)
        if (semester.periods.size > 30) issue(null, "periods", SemesterSyncIssueCode.TOO_MANY_PERIODS)
        var previousEnd = ""
        semester.periods.forEachIndexed { index, period ->
            if (!clockPattern.matches(period.start) || !clockPattern.matches(period.end) ||
                period.start >= period.end || period.start < previousEnd) {
                issue(null, "periods[" + index + "]", SemesterSyncIssueCode.INVALID_PERIOD)
            }
            previousEnd = period.end
        }

        val termCandidate = candidate("semester", snapshot.semesterId, buildJsonObject {
            put("title", snapshot.title)
            put("monday", semester.monday)
            put("weeks", semester.weeks)
            put("timezone", snapshot.timezone)
            // Explicit empty arrays clear confirmed school periods rather than implying a PATCH.
            put("periods", JsonArray(semester.periods.map { period -> buildJsonObject {
                put("start", period.start)
                put("end", period.end)
            } }))
        }, null)
        val courses = mutableListOf<SemesterSyncCandidate>()
        val lessons = mutableListOf<SemesterSyncCandidate>()
        val seen = mutableSetOf<Lesson>()
        semester.rows.forEachIndexed { index, row ->
            text(row.title, 200, true, index, "title")
            text(row.teacher, 100, false, index, "teacher")
            text(row.location, 200, false, index, "location")
            if (!seen.add(row)) issue(index, "row", SemesterSyncIssueCode.DUPLICATE_LESSON)
            val date = parseDate(row.date)
            if (date == null) issue(index, "date", SemesterSyncIssueCode.INVALID_DATE)
            if (row.week !in 1..semester.weeks || row.week !in 1..53) {
                issue(index, "week", SemesterSyncIssueCode.INVALID_WEEKS)
            } else if (monday != null && date != null) {
                val days = ChronoUnit.DAYS.between(monday, date)
                if (days < 0 || days / 7 + 1 != row.week.toLong()) issue(index, "week", SemesterSyncIssueCode.DATE_WEEK_MISMATCH)
            }
            val hasSections = row.periodStart != null || row.periodEnd != null
            val validSections = row.periodStart != null && row.periodEnd != null &&
                row.periodStart in 1..30 && row.periodEnd in row.periodStart..30
            if (hasSections && (!validSections || semester.version == 1)) {
                issue(index, "period_start/period_end", SemesterSyncIssueCode.INVALID_PERIOD_RANGE)
            }

            var begin: Instant? = null
            var end: Instant? = null
            if (row.start.isEmpty() && row.end.isEmpty()) {
                if (!validSections || semester.version == 1) issue(index, "start/end", SemesterSyncIssueCode.MISSING_TIME)
            } else {
                val validStart = clockPattern.matches(row.start)
                val validEnd = clockPattern.matches(row.end)
                if (!validStart) issue(index, "start", SemesterSyncIssueCode.INVALID_CLOCK)
                if (!validEnd) issue(index, "end", SemesterSyncIssueCode.INVALID_CLOCK)
                if (validStart && validEnd) {
                    when {
                        row.start > row.end -> issue(index, "start/end", SemesterSyncIssueCode.UNSUPPORTED_CROSS_DAY)
                        row.start == row.end -> issue(index, "start/end", SemesterSyncIssueCode.INVALID_TIME_RANGE)
                        date != null && zone != null -> {
                            begin = instant(date, row.start, zone, index, "start", ::issue)
                            end = instant(date, row.end, zone, index, "end", ::issue)
                            if (begin != null && end != null) {
                                val duration = Duration.between(begin, end)
                                if (duration.isZero || duration.isNegative || duration > Duration.ofDays(1)) {
                                    issue(index, "start/end", SemesterSyncIssueCode.DURATION_OUT_OF_RANGE)
                                }
                            }
                        }
                    }
                }
            }
            val ids = snapshot.rowIds.getOrNull(index) ?: return@forEachIndexed
            courses += candidate("course", ids.courseId, buildJsonObject {
                put("semester_id", snapshot.semesterId)
                put("title", row.title)
                put("teacher", row.teacher)
            }, index)
            lessons += candidate("lesson", ids.lessonId, buildJsonObject {
                put("semester_id", snapshot.semesterId)
                put("course_id", ids.courseId)
                put("date", row.date)
                put("week", row.week)
                put("location", row.location)
                put("period_start", row.periodStart?.let { JsonPrimitive(it) } ?: JsonNull)
                put("period_end", row.periodEnd?.let { JsonPrimitive(it) } ?: JsonNull)
                put("timezone", snapshot.timezone)
                put("started_at", begin?.let { JsonPrimitive(it.toString()) } ?: JsonNull)
                put("ended_at", end?.let { JsonPrimitive(it.toString()) } ?: JsonNull)
            }, index)
        }
        return if (issues.isEmpty()) SemesterSyncProjectionResult.Success(listOf(termCandidate) + courses + lessons)
        else SemesterSyncProjectionResult.Failure(issues.toList())
    }

    private fun parseDate(value: String): LocalDate? = try {
        if (!dayPattern.matches(value)) null else LocalDate.parse(value).takeIf { it.year in 1..9999 }
    } catch (_: DateTimeException) {
        null
    }

    private fun instant(
        date: LocalDate,
        clock: String,
        zone: ZoneId,
        rowIndex: Int,
        field: String,
        issue: (Int?, String, SemesterSyncIssueCode) -> Unit,
    ): Instant? {
        val local = LocalDateTime.of(date, LocalTime.parse(clock))
        val offsets = zone.rules.getValidOffsets(local)
        return when (offsets.size) {
            0 -> { issue(rowIndex, field, SemesterSyncIssueCode.DST_GAP); null }
            1 -> {
                val value = local.toInstant(offsets.single())
                if (value.atOffset(ZoneOffset.UTC).year !in 1..9999) {
                    issue(rowIndex, field, SemesterSyncIssueCode.UTC_OUT_OF_RANGE)
                    null
                } else value
            }
            else -> { issue(rowIndex, field, SemesterSyncIssueCode.DST_OVERLAP); null }
        }
    }
}
