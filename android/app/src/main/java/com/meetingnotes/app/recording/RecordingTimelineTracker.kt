package com.meetingnotes.app.recording

import com.meetingnotes.app.data.RecordingSegment
import com.meetingnotes.app.data.RecordingTimeline
import com.meetingnotes.app.data.RecordingClockAnchor
import java.time.Instant
import kotlin.math.abs

/** Tracks capture boundaries independently of wall-clock changes and paused time. */
internal class RecordingTimelineTracker(
    private val startedWallMs: Long,
    private val startedElapsedMs: Long,
    private val timezone: String,
    private val clockAnchor: RecordingClockAnchor? = null,
) {
    private var openWallMs: Long? = startedWallMs
    private var openElapsedMs: Long = startedElapsedMs
    private var audioMs: Long = 0L
    private val completed = mutableListOf<RecordingSegment>()
    private var previousWallMs = startedWallMs
    private var previousElapsedMs = startedElapsedMs
    private var clockChanged = false

    fun durationMs(elapsedMs: Long): Long = audioMs +
        if (openWallMs == null) 0L else (elapsedMs - openElapsedMs).coerceAtLeast(0L)

    fun observe(wallMs: Long, elapsedMs: Long) {
        if (elapsedMs < previousElapsedMs ||
            abs((wallMs - previousWallMs) - (elapsedMs - previousElapsedMs)) > 2_000L ||
            abs((wallMs - startedWallMs) - (elapsedMs - startedElapsedMs)) > 2_000L) clockChanged = true
        previousWallMs = wallMs
        previousElapsedMs = elapsedMs
    }

    fun pause(wallMs: Long, elapsedMs: Long) {
        val start = openWallMs ?: return
        observe(wallMs, elapsedMs)
        val endOffset = durationMs(elapsedMs)
        completed += RecordingSegment(utc(start), utc(wallMs), audioMs, endOffset)
        audioMs = endOffset
        openWallMs = null
    }

    fun resume(wallMs: Long, elapsedMs: Long) {
        if (openWallMs != null) return
        observe(wallMs, elapsedMs)
        openWallMs = wallMs
        openElapsedMs = elapsedMs
    }

    /** An in-progress segment deliberately has no invented end in the durable checkpoint. */
    fun checkpoint(wallMs: Long, elapsedMs: Long): RecordingTimeline {
        observe(wallMs, elapsedMs)
        val open = openWallMs?.let { RecordingSegment(utc(it), audioStartMs = audioMs) }
        return timeline(completed + listOfNotNull(open))
    }

    fun finish(wallMs: Long, elapsedMs: Long, interrupted: Boolean): RecordingTimeline {
        pause(wallMs, elapsedMs)
        observe(wallMs, elapsedMs)
        return timeline(completed.toList()).copy(
            endedAt = utc(wallMs), deviceEndedAtMs = wallMs, interrupted = interrupted,
            clockAnchor = clockAnchor?.copy(recordingEndedElapsedMs = elapsedMs),
        )
    }

    private fun timeline(segments: List<RecordingSegment>) = RecordingTimeline(
        startedAt = utc(startedWallMs), deviceStartedAtMs = startedWallMs, timezone = timezone,
        clockStatus = if (clockChanged) "device_clock_changed" else "device_unverified",
        segments = segments,
        clockAnchor = clockAnchor,
    )

    private fun utc(wallMs: Long): String = Instant.ofEpochMilli(wallMs).toString()
}
