package com.meetingnotes.app.course

import com.meetingnotes.app.data.RecordingTimeline
import java.security.MessageDigest
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive

@Serializable
internal data class RecordingCourseRef(
    val semesterId: String, val courseId: String, val lessonId: String,
    val title: String, val date: String, val start: String, val end: String, val timezone: String,
    val periodStart: Int? = null, val periodEnd: Int? = null,
)

/** Real overlap only. Audio offsets remain the observed whole-segment bounds, never interpolated. */
internal data class RecordingCourseOverlap(
    val segmentIndex: Int, val startedAt: Instant, val endedAt: Instant,
    val segmentAudioStartMs: Long, val segmentAudioEndMs: Long,
)

internal data class RecordingCourseCandidate(val course: RecordingCourseRef, val overlaps: List<RecordingCourseOverlap>)

internal enum class RecordingCourseMatchReason {
    MISSING_TIMELINE, INVALID_TIMELINE, INCOMPLETE_TIMELINE, MISSING_SEMESTER, INVALID_SEMESTER,
    UNVERIFIED_TIME, UNKNOWN_LESSON_TIME, MULTIPLE_LESSONS, NO_MATCH, PARTIAL_COVERAGE, VERIFIED_UNIQUE,
}

/**
 * Future input contract, not an assertion made by this module. A producer must independently
 * verify UTC for these exact historical segments. Current server-relative measurements do not
 * qualify. The bound includes all timestamp error and applies to the entire captured timeline.
 */
internal data class RecordingCourseUtcEvidence(
    val timelineSha256: String, val uncertaintyMs: Long, val utcVerified: Boolean,
)

internal data class RecordingCourseMatch(
    val reason: RecordingCourseMatchReason, val candidates: List<RecordingCourseCandidate>,
    val automatic: RecordingCourseRef? = null,
)

/** Pure suggestions, with no file writes, clock correction, migration or title-based merging. */
internal object RecordingCourseAssociationEngine {
    fun timelineSha256(timeline: RecordingTimeline): String = MessageDigest.getInstance("SHA-256")
        .digest(Json.encodeToString(timeline).encodeToByteArray()).joinToString("") { "%02x".format(it) }

    fun match(
        timeline: RecordingTimeline?, snapshot: SemesterSnapshot?, evidence: RecordingCourseUtcEvidence? = null,
    ): RecordingCourseMatch {
        if (timeline == null) return result(RecordingCourseMatchReason.MISSING_TIMELINE)
        if (snapshot == null) return result(RecordingCourseMatchReason.MISSING_SEMESTER)
        val projected = SemesterSyncProjection.project(snapshot) as? SemesterSyncProjectionResult.Success
            ?: return result(RecordingCourseMatchReason.INVALID_SEMESTER)
        val parsed = parseTimeline(timeline) ?: return result(RecordingCourseMatchReason.INVALID_TIMELINE)
        val zone = ZoneId.of(snapshot.timezone)
        val lessons = projected.items.filter { it.kind == "lesson" }
        var missingClockOnActiveDate = false
        val candidates = snapshot.semester.rows.mapIndexedNotNull { index, row ->
            val lesson = lessons[index].data
            val begin = lesson["started_at"]?.jsonPrimitive?.contentOrNull?.let(Instant::parse)
            val end = lesson["ended_at"]?.jsonPrimitive?.contentOrNull?.let(Instant::parse)
            if (begin == null || end == null) {
                val day = LocalDate.parse(row.date)
                if (parsed.segments.any { day >= it.start.atZone(zone).toLocalDate() &&
                        day <= it.end.atZone(zone).toLocalDate() }) missingClockOnActiveDate = true
                return@mapIndexedNotNull null
            }
            val overlaps = parsed.segments.mapNotNull { segment ->
                val startOverlap = maxOf(segment.start, begin)
                val endOverlap = minOf(segment.end, end)
                if (startOverlap >= endOverlap) null else RecordingCourseOverlap(
                    segment.index, startOverlap, endOverlap, segment.audioStart, segment.audioEnd,
                )
            }
            if (overlaps.isEmpty()) null else RecordingCourseCandidate(ref(snapshot, index), overlaps)
        }
        val verified = evidence != null && evidence.utcVerified && evidence.uncertaintyMs in 0..MAX_UNCERTAINTY_MS &&
            evidence.timelineSha256 == timelineSha256(timeline) && timeline.clockStatus == "device_unverified"
        val reason = when {
            !parsed.complete -> RecordingCourseMatchReason.INCOMPLETE_TIMELINE
            !verified -> RecordingCourseMatchReason.UNVERIFIED_TIME
            missingClockOnActiveDate -> RecordingCourseMatchReason.UNKNOWN_LESSON_TIME
            candidates.isEmpty() -> RecordingCourseMatchReason.NO_MATCH
            candidates.size > 1 -> RecordingCourseMatchReason.MULTIPLE_LESSONS
            else -> {
                val candidate = candidates.single()
                val rowIndex = snapshot.rowIds.indexOfFirst { it.lessonId == candidate.course.lessonId }
                val lesson = lessons[rowIndex].data
                val begin = Instant.parse(lesson.getValue("started_at").jsonPrimitive.content)
                val end = Instant.parse(lesson.getValue("ended_at").jsonPrimitive.content)
                val error = requireNotNull(evidence).uncertaintyMs
                val contained = parsed.segments.all { segment ->
                    segment.start.minusMillis(error) >= begin && segment.end.plusMillis(error) <= end
                }
                // A second class inside the uncertainty envelope also prevents a unique match.
                val potentialOther = lessons.any { item ->
                    if (item.objectId == candidate.course.lessonId) false else {
                        val s = item.data["started_at"]?.jsonPrimitive?.contentOrNull?.let(Instant::parse)
                        val e = item.data["ended_at"]?.jsonPrimitive?.contentOrNull?.let(Instant::parse)
                        s != null && e != null && parsed.segments.any { segment ->
                            segment.start.minusMillis(error) < e && segment.end.plusMillis(error) > s
                        }
                    }
                }
                if (contained && !potentialOther) RecordingCourseMatchReason.VERIFIED_UNIQUE
                else RecordingCourseMatchReason.PARTIAL_COVERAGE
            }
        }
        return RecordingCourseMatch(reason, candidates,
            candidates.singleOrNull()?.course?.takeIf { reason == RecordingCourseMatchReason.VERIFIED_UNIQUE })
    }

    internal fun ref(snapshot: SemesterSnapshot, index: Int): RecordingCourseRef {
        val row = snapshot.semester.rows[index]
        val ids = snapshot.rowIds[index]
        return RecordingCourseRef(snapshot.semesterId, ids.courseId, ids.lessonId,
            row.title, row.date, row.start, row.end, snapshot.timezone, row.periodStart, row.periodEnd)
    }

    private data class Segment(val index: Int, val start: Instant, val end: Instant, val audioStart: Long, val audioEnd: Long)
    private data class Parsed(val segments: List<Segment>, val complete: Boolean)

    private fun parseTimeline(timeline: RecordingTimeline): Parsed? = try {
        require(timeline.version == 1 && timeline.segments.size in 1..10000)
        require(timeline.timezone in ZoneId.getAvailableZoneIds())
        require(timeline.clockStatus in setOf("device_unverified", "device_clock_changed"))
        val start = Instant.parse(timeline.startedAt)
        require(start.toEpochMilli() == timeline.deviceStartedAtMs)
        val end = timeline.endedAt?.let(Instant::parse)
        require((end == null) == (timeline.deviceEndedAtMs == null))
        if (end != null) require(end > start && end.toEpochMilli() == timeline.deviceEndedAtMs)
        var lastEnd = start
        var lastAudio = 0L
        var missingEnd = false
        val closed = timeline.segments.mapIndexedNotNull { index, segment ->
            require(!missingEnd && segment.audioStartMs == lastAudio && segment.audioStartMs >= 0L)
            val segmentStart = Instant.parse(segment.startedAt)
            require(segmentStart >= lastEnd && segmentStart >= start && (end == null || segmentStart <= end))
            val segmentEnd = segment.endedAt?.let(Instant::parse)
            require((segmentEnd == null) == (segment.audioEndMs == null))
            if (segmentEnd == null) {
                missingEnd = true
                require(index == timeline.segments.lastIndex)
                null
            } else {
                val audioEnd = requireNotNull(segment.audioEndMs)
                require(segmentEnd > segmentStart && audioEnd > segment.audioStartMs && (end == null || segmentEnd <= end))
                // Monotonic audio and wall durations must agree before these bounds are useful.
                require(kotlin.math.abs(Duration.between(segmentStart, segmentEnd).toMillis() -
                    (audioEnd - segment.audioStartMs)) <= 2000L)
                lastEnd = segmentEnd
                lastAudio = audioEnd
                Segment(index, segmentStart, segmentEnd, segment.audioStartMs, audioEnd)
            }
        }
        Parsed(closed, end != null && !timeline.interrupted && !missingEnd && closed.isNotEmpty())
    } catch (_: RuntimeException) { null }

    private fun result(reason: RecordingCourseMatchReason) = RecordingCourseMatch(reason, emptyList())
    private const val MAX_UNCERTAINTY_MS = 60_000L
}
