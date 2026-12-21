package com.meetingnotes.app.course

import com.meetingnotes.app.data.PERSONAL_SYNC_MAX_REVISION
import com.meetingnotes.app.data.PersonalSyncItem
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull
import java.time.DateTimeException
import java.time.DayOfWeek
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale

internal enum class SemesterSyncImportIssueCode {
    INVALID_ID, DUPLICATE_ID, INVALID_REVISION, TOMBSTONE, MISSING_DATA, UNSUPPORTED_KIND,
    MISSING_SEMESTER, MULTIPLE_SEMESTERS, WRONG_SEMESTER, UNKNOWN_FIELD, REQUIRED,
    INVALID_TYPE, INVALID_TEXT, TEXT_TOO_LONG, INVALID_TIMEZONE, UNSUPPORTED_TIMEZONE,
    INVALID_DATE, INVALID_WEEKS, DATE_WEEK_MISMATCH, INVALID_PERIODS, INVALID_PERIOD_RANGE,
    MISSING_TIME, INVALID_UTC, INVALID_TIME_RANGE, UNSUPPORTED_CROSS_DAY,
    UNSUPPORTED_PRECISION, UNSUPPORTED_DST_OVERLAP, MISSING_PARENT, ORPHAN_COURSE,
    UNSUPPORTED_SHARED_COURSE, INVALID_ROW_COUNT, DUPLICATE_LESSON, PAYLOAD_TOO_LARGE,
    SEMESTER_TOO_LARGE, INVALID_SEMESTER,
}

/** rowIndex is the zero-based position after sorting lesson IDs, independent of input order. */
internal data class SemesterSyncImportIssue(
    val rowIndex: Int?, val field: String, val code: SemesterSyncImportIssueCode,
)

internal sealed interface SemesterSyncImportResult {
    data class Success(val snapshot: SemesterSnapshot) : SemesterSyncImportResult
    data class Failure(val issues: List<SemesterSyncImportIssue>) : SemesterSyncImportResult
}

/**
 * Lossless local-format projection, not proof that a remote semester is complete.
 * The caller must first validate the complete publication/manifest. No IDs or revisions are made.
 */
internal object SemesterSyncImport {
    private val idPattern = Regex("[A-Za-z0-9][A-Za-z0-9._:-]{0,99}")
    private val clockPattern = Regex("([01][0-9]|2[0-3]):[0-5][0-9]")
    private val dayPattern = Regex("[0-9]{4}-[0-9]{2}-[0-9]{2}")
    private val utcPattern = Regex("[0-9]{4}-[0-9]{2}-[0-9]{2}T(?:[01][0-9]|2[0-3]):[0-5][0-9]:[0-5][0-9](?:\\.[0-9]{1,9})?(?:Z|\\+00:00)")
    private val clockFormat = DateTimeFormatter.ofPattern("HH:mm", Locale.ROOT)

    /** Old object-protocol input: reject tombstones and invalid revisions before shared parsing. */
    fun project(items: List<PersonalSyncItem>, targetSemesterId: String): SemesterSyncImportResult {
        val issues = mutableListOf<SemesterSyncImportIssue>()
        items.forEach { item ->
            if (item.revision !in 1..PERSONAL_SYNC_MAX_REVISION) {
                issues += SemesterSyncImportIssue(null, "revision", SemesterSyncImportIssueCode.INVALID_REVISION)
            }
            if (item.deletedAt != null) issues += SemesterSyncImportIssue(null, "deleted_at", SemesterSyncImportIssueCode.TOMBSTONE)
            if (item.data == null) issues += SemesterSyncImportIssue(null, "data", SemesterSyncImportIssueCode.MISSING_DATA)
        }
        return parse(items.map { RawItem(it.kind, it.objectId, it.data) }, targetSemesterId, issues)
    }

    /** Candidate input carries no tombstones or revisions; publication validation stays with caller. */
    fun projectCandidates(items: List<SemesterSyncCandidate>, targetSemesterId: String): SemesterSyncImportResult =
        parse(items.map { RawItem(it.kind, it.objectId, it.data) }, targetSemesterId, mutableListOf())

    private data class RawItem(val kind: String, val objectId: String, val data: JsonObject?)
    private data class Term(val title: String, val monday: String, val weeks: Int, val timezone: String,
        val zone: ZoneId, val periods: List<SchoolPeriod>)
    private data class Course(val id: String, val semesterId: String, val title: String, val teacher: String)
    private data class ParsedLesson(val index: Int, val id: String, val semesterId: String, val courseId: String,
        val date: String, val week: Int, val location: String, val periodStart: Int?, val periodEnd: Int?,
        val timezone: String?, val startedAt: String?, val endedAt: String?)

    private fun parse(raw: List<RawItem>, targetId: String, issues: MutableList<SemesterSyncImportIssue>): SemesterSyncImportResult {
        fun issue(row: Int?, field: String, code: SemesterSyncImportIssueCode) {
            issues += SemesterSyncImportIssue(row, field, code)
        }
        fun failed() = SemesterSyncImportResult.Failure(issues.distinct())
        if (!idPattern.matches(targetId)) issue(null, "targetSemesterId", SemesterSyncImportIssueCode.INVALID_ID)
        val seenIds = mutableSetOf<String>()
        raw.forEach { item ->
            if (item.kind !in setOf("semester", "course", "lesson")) issue(null, "kind", SemesterSyncImportIssueCode.UNSUPPORTED_KIND)
            if (!idPattern.matches(item.objectId)) issue(null, "object_id", SemesterSyncImportIssueCode.INVALID_ID)
            if (!seenIds.add(item.objectId)) issue(null, "object_id", SemesterSyncImportIssueCode.DUPLICATE_ID)
        }
        val terms = raw.filter { it.kind == "semester" }
        if (terms.isEmpty()) issue(null, "semester", SemesterSyncImportIssueCode.MISSING_SEMESTER)
        if (terms.size > 1) issue(null, "semester", SemesterSyncImportIssueCode.MULTIPLE_SEMESTERS)
        val termItem = terms.singleOrNull() ?: return failed()
        if (termItem.objectId != targetId) issue(null, "semester_id", SemesterSyncImportIssueCode.WRONG_SEMESTER)
        val termData = termItem.data ?: return failed()
        val term = parseTerm(Reader(termData, null, issues)) ?: return failed()
        val lessonItems = raw.filter { it.kind == "lesson" }.sortedBy { it.objectId }
        if (lessonItems.size !in 1..5000) issue(null, "rows", SemesterSyncImportIssueCode.INVALID_ROW_COUNT)
        val lessons = lessonItems.mapIndexedNotNull { index, item ->
            item.data?.let { parseLesson(item.objectId, index, Reader(it, index, issues)) }
        }
        val lessonsByCourse = lessons.groupBy { it.courseId }
        val courses = raw.filter { it.kind == "course" }.mapNotNull { item ->
            val row = lessonsByCourse[item.objectId]?.firstOrNull()?.index
            item.data?.let { parseCourse(item.objectId, Reader(it, row, issues)) }
        }
        courses.forEach { course ->
            val related = lessonsByCourse[course.id].orEmpty()
            if (course.semesterId != targetId) issue(related.firstOrNull()?.index, "semester_id", SemesterSyncImportIssueCode.WRONG_SEMESTER)
            if (related.isEmpty()) issue(null, "course_id", SemesterSyncImportIssueCode.ORPHAN_COURSE)
            if (related.size > 1) related.forEach { issue(it.index, "course_id", SemesterSyncImportIssueCode.UNSUPPORTED_SHARED_COURSE) }
        }
        val courseById = courses.associateBy { it.id }
        val rows = mutableListOf<Lesson>()
        val rowIds = mutableMapOf<Lesson, SemesterRowIds>()
        lessons.forEach { lesson ->
            val index = lesson.index
            if (lesson.semesterId != targetId) issue(index, "semester_id", SemesterSyncImportIssueCode.WRONG_SEMESTER)
            val course = courseById[lesson.courseId]
            if (course == null) issue(index, "course_id", SemesterSyncImportIssueCode.MISSING_PARENT)
            val date = parseDate(lesson.date)
            if (date == null) issue(index, "date", SemesterSyncImportIssueCode.INVALID_DATE)
            if (lesson.week !in 1..term.weeks) issue(index, "week", SemesterSyncImportIssueCode.INVALID_WEEKS)
            else if (date != null) {
                val days = ChronoUnit.DAYS.between(LocalDate.parse(term.monday), date)
                if (days < 0 || days / 7 + 1 != lesson.week.toLong()) issue(index, "week", SemesterSyncImportIssueCode.DATE_WEEK_MISMATCH)
            }
            val hasSections = lesson.periodStart != null || lesson.periodEnd != null
            val validSections = lesson.periodStart != null && lesson.periodEnd != null &&
                lesson.periodStart in 1..30 && lesson.periodEnd in lesson.periodStart..30
            if (hasSections && !validSections) issue(index, "period_start/period_end", SemesterSyncImportIssueCode.INVALID_PERIOD_RANGE)
            if (lesson.timezone != null && lesson.timezone != term.timezone) {
                issue(index, "timezone", SemesterSyncImportIssueCode.UNSUPPORTED_TIMEZONE)
            }
            var start = ""
            var end = ""
            if (lesson.startedAt == null && lesson.endedAt == null) {
                if (!validSections) issue(index, "started_at/ended_at", SemesterSyncImportIssueCode.MISSING_TIME)
            } else if (lesson.startedAt == null || lesson.endedAt == null) {
                issue(index, "started_at/ended_at", SemesterSyncImportIssueCode.MISSING_TIME)
            } else {
                if (lesson.timezone == null) issue(index, "timezone", SemesterSyncImportIssueCode.REQUIRED)
                val begin = parseUtc(lesson.startedAt)
                val finish = parseUtc(lesson.endedAt)
                if (begin == null) issue(index, "started_at", SemesterSyncImportIssueCode.INVALID_UTC)
                if (finish == null) issue(index, "ended_at", SemesterSyncImportIssueCode.INVALID_UTC)
                if (begin != null && finish != null) {
                    val duration = Duration.between(begin, finish)
                    if (duration.isZero || duration.isNegative || duration > Duration.ofDays(1)) {
                        issue(index, "started_at/ended_at", SemesterSyncImportIssueCode.INVALID_TIME_RANGE)
                    }
                    val localBegin = begin.atZone(term.zone)
                    val localEnd = finish.atZone(term.zone)
                    if (localBegin.year !in 1..9999 || localEnd.year !in 1..9999 || localBegin.toLocalDate() != date) {
                        issue(index, "date", SemesterSyncImportIssueCode.INVALID_DATE)
                    }
                    if (localBegin.toLocalDate() != localEnd.toLocalDate()) {
                        issue(index, "started_at/ended_at", SemesterSyncImportIssueCode.UNSUPPORTED_CROSS_DAY)
                    }
                    listOf("started_at" to localBegin, "ended_at" to localEnd).forEach { (field, local) ->
                        if (local.second != 0 || local.nano != 0) issue(index, field, SemesterSyncImportIssueCode.UNSUPPORTED_PRECISION)
                        if (term.zone.rules.getValidOffsets(local.toLocalDateTime()).size != 1) {
                            issue(index, field, SemesterSyncImportIssueCode.UNSUPPORTED_DST_OVERLAP)
                        }
                    }
                    start = clockFormat.format(localBegin)
                    end = clockFormat.format(localEnd)
                    if (start >= end) issue(index, "started_at/ended_at", SemesterSyncImportIssueCode.INVALID_TIME_RANGE)
                }
            }
            if (course != null) {
                val row = Lesson(course.title, lesson.date, start, end, lesson.location, course.teacher,
                    lesson.week, lesson.periodStart, lesson.periodEnd)
                if (rowIds.put(row, SemesterRowIds(course.id, lesson.id)) != null) {
                    issue(index, "row", SemesterSyncImportIssueCode.DUPLICATE_LESSON)
                }
                rows += row
            }
        }
        if (issues.isNotEmpty()) return failed()
        val semester = Semester(2, term.monday, term.weeks, rows, term.periods)
        val bytes = Json.encodeToString(semester).encodeToByteArray()
        if (bytes.size > 2 * 1024 * 1024) {
            issue(null, "semester", SemesterSyncImportIssueCode.SEMESTER_TOO_LARGE)
            return failed()
        }
        val normalized = try { Semester.read(bytes.inputStream()) } catch (_: Exception) {
            issue(null, "semester", SemesterSyncImportIssueCode.INVALID_SEMESTER)
            return failed()
        }
        return SemesterSyncImportResult.Success(SemesterSnapshot(1, targetId, term.title, term.timezone,
            normalized, normalized.rows.map { checkNotNull(rowIds[it]) }))
    }

    private fun parseTerm(reader: Reader): Term? = with(reader) {
        allowed(setOf("title", "monday", "weeks", "timezone", "periods"))
        val title = string("title")
        val monday = string("monday")
        val weeks = integer("weeks")
        val timezone = string("timezone")
        if (title != null) text(title, "title", 200, true, countCodePoints = true)
        val date = monday?.let(::parseDate)
        if (date == null || date.dayOfWeek != DayOfWeek.MONDAY) issue("monday", SemesterSyncImportIssueCode.INVALID_DATE)
        if (weeks != null && weeks !in 1..53) issue("weeks", SemesterSyncImportIssueCode.INVALID_WEEKS)
        val zone = timezone?.takeIf { it.length in 1..100 && it in ZoneId.getAvailableZoneIds() }?.let(ZoneId::of)
        if (zone == null) issue("timezone", SemesterSyncImportIssueCode.INVALID_TIMEZONE)
        val periods = mutableListOf<SchoolPeriod>()
        if (data.containsKey("periods")) {
            val array = data["periods"] as? JsonArray
            if (array == null) issue("periods", SemesterSyncImportIssueCode.INVALID_TYPE)
            else if (array.size > 30) issue("periods", SemesterSyncImportIssueCode.INVALID_PERIODS)
            array?.forEach { value ->
                val period = value as? JsonObject
                if (period == null) issue("periods", SemesterSyncImportIssueCode.INVALID_TYPE)
                else {
                    val part = Reader(period, rowIndex, issues)
                    part.allowed(setOf("start", "end"), "periods")
                    val start = part.string("start", field = "periods")
                    val end = part.string("end", field = "periods")
                    if (start != null && end != null) {
                        if (!clockPattern.matches(start) || !clockPattern.matches(end) || start >= end ||
                            periods.lastOrNull()?.end?.let { start < it } == true) issue("periods", SemesterSyncImportIssueCode.INVALID_PERIODS)
                        periods += SchoolPeriod(start, end)
                    }
                }
            }
        }
        if (title == null || monday == null || weeks == null || timezone == null || zone == null || date == null) null
        else Term(title, monday, weeks, timezone, zone, periods)
    }

    private fun parseCourse(id: String, reader: Reader): Course? = with(reader) {
        allowed(setOf("semester_id", "title", "teacher"))
        val semesterId = string("semester_id")
        val title = string("title")
        val teacher = string("teacher", default = "")
        if (semesterId != null) reference(semesterId, "semester_id")
        if (title != null) text(title, "title", 512, true)
        if (teacher != null) text(teacher, "teacher", 512, false)
        if (semesterId == null || title == null || teacher == null) null else Course(id, semesterId, title, teacher)
    }

    private fun parseLesson(id: String, index: Int, reader: Reader): ParsedLesson? = with(reader) {
        allowed(setOf("semester_id", "course_id", "date", "week", "location", "period_start", "period_end", "timezone", "started_at", "ended_at"))
        val semesterId = string("semester_id")
        val courseId = string("course_id")
        val date = string("date")
        val week = integer("week")
        val location = string("location", default = "")
        if (semesterId != null) reference(semesterId, "semester_id")
        if (courseId != null) reference(courseId, "course_id")
        if (location != null) text(location, "location", 512, false)
        val first = nullableInteger("period_start")
        val last = nullableInteger("period_end")
        val timezone = nullableString("timezone")
        val begin = nullableString("started_at")
        val end = nullableString("ended_at")
        if (semesterId == null || courseId == null || date == null || week == null || location == null) null
        else ParsedLesson(index, id, semesterId, courseId, date, week, location, first, last, timezone, begin, end)
    }

    private class Reader(val data: JsonObject, val rowIndex: Int?, val issues: MutableList<SemesterSyncImportIssue>) {
        fun issue(field: String, code: SemesterSyncImportIssueCode) { issues += SemesterSyncImportIssue(rowIndex, field, code) }
        fun allowed(fields: Set<String>, field: String = "data") {
            if (data.keys.any { it !in fields }) issue(field, SemesterSyncImportIssueCode.UNKNOWN_FIELD)
            if (data.toString().toByteArray(Charsets.UTF_8).size > 32 * 1024) issue(field, SemesterSyncImportIssueCode.PAYLOAD_TOO_LARGE)
        }
        fun string(key: String, default: String? = null, field: String = key): String? {
            if (!data.containsKey(key)) {
                if (default == null) issue(field, SemesterSyncImportIssueCode.REQUIRED)
                return default
            }
            val value = data[key] as? JsonPrimitive
            if (value == null || value === JsonNull || !value.isString) { issue(field, SemesterSyncImportIssueCode.INVALID_TYPE); return null }
            return value.content
        }
        fun nullableString(key: String): String? = if (data[key] == null || data[key] === JsonNull) null else string(key)
        fun integer(key: String): Int? {
            if (!data.containsKey(key)) { issue(key, SemesterSyncImportIssueCode.REQUIRED); return null }
            val value = data[key] as? JsonPrimitive
            if (value == null || value.isString || value.intOrNull == null) { issue(key, SemesterSyncImportIssueCode.INVALID_TYPE); return null }
            return value.intOrNull
        }
        fun nullableInteger(key: String): Int? = if (data[key] == null || data[key] === JsonNull) null else integer(key)
        fun reference(value: String, field: String) {
            if (!idPattern.matches(value)) issue(field, SemesterSyncImportIssueCode.INVALID_ID)
        }
        fun text(value: String, field: String, maximum: Int, required: Boolean, countCodePoints: Boolean = false) {
            if (required && value.isBlank()) issue(field, SemesterSyncImportIssueCode.REQUIRED)
            val length = if (countCodePoints) value.codePointCount(0, value.length) else value.length
            if (length > maximum) issue(field, SemesterSyncImportIssueCode.TEXT_TOO_LONG)
            if (value.any { it.isISOControl() }) issue(field, SemesterSyncImportIssueCode.INVALID_TEXT)
        }
    }

    private fun parseDate(value: String): LocalDate? = try {
        if (!dayPattern.matches(value)) null else LocalDate.parse(value).takeIf { it.year in 1..9999 }
    } catch (_: DateTimeException) { null }

    private fun parseUtc(value: String): Instant? = try {
        if (!utcPattern.matches(value)) null else Instant.parse(value).takeIf { it.atOffset(ZoneOffset.UTC).year in 1..9999 }
    } catch (_: DateTimeException) { null }
}
