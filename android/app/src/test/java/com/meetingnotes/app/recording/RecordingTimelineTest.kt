package com.meetingnotes.app.recording

import com.meetingnotes.app.data.LocalRecording
import com.meetingnotes.app.data.RecordingCreateRequest
import com.meetingnotes.app.data.RecordingTimeline
import com.meetingnotes.app.data.afterInterruptedCapture
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.*
import org.junit.Test
import java.time.Instant

class RecordingTimelineTest {
    private val wall = Instant.parse("2026-12-17T00:00:00.123Z").toEpochMilli()
    private fun tracker() = RecordingTimelineTracker(wall, 1_000L, "Asia/Shanghai")

    @Test fun pausedTimeStaysInRealityButNotInAudioOffsets() {
        val track = tracker()
        track.pause(wall + 60_000L, 61_000L)
        track.resume(wall + 3_660_000L, 3_661_000L)
        val finished = track.finish(wall + 3_720_000L, 3_721_000L, interrupted = false)
        assertEquals(120_000L, track.durationMs(3_721_000L))
        assertEquals(Instant.ofEpochMilli(wall + 3_720_000L).toString(), finished.endedAt)
        assertEquals(wall + 3_720_000L, finished.deviceEndedAtMs)
        assertEquals("Asia/Shanghai", finished.timezone)
        assertEquals("device_unverified", finished.clockStatus)
        assertFalse(finished.interrupted)
        assertEquals(2, finished.segments.size)
        assertEquals(0L, finished.segments[0].audioStartMs)
        assertEquals(60_000L, finished.segments[0].audioEndMs)
        assertEquals(60_000L, finished.segments[1].audioStartMs)
        assertEquals(120_000L, finished.segments[1].audioEndMs)
        assertEquals(Instant.ofEpochMilli(wall + 3_660_000L).toString(), finished.segments[1].startedAt)
    }

    @Test fun stoppingWhilePausedRecordsStopTimeWithoutAnotherAudioSegment() {
        val track = tracker()
        track.pause(wall + 10_000L, 11_000L)
        val finished = track.finish(wall + 86_400_000L, 86_401_000L, interrupted = false)
        assertEquals(10_000L, track.durationMs(86_401_000L))
        assertEquals(1, finished.segments.size)
        assertEquals(Instant.ofEpochMilli(wall + 10_000L).toString(), finished.segments.single().endedAt)
        assertEquals(Instant.ofEpochMilli(wall + 86_400_000L).toString(), finished.endedAt)
    }

    @Test fun aWallClockChangeDoesNotChangeMonotonicAudioOffsetsOrClaimTrust() {
        val track = tracker()
        val finished = track.finish(wall - 50_000L, 11_000L, interrupted = false)
        assertEquals(10_000L, track.durationMs(11_000L))
        assertEquals(10_000L, finished.segments.single().audioEndMs)
        assertEquals("device_clock_changed", finished.clockStatus)
        assertEquals(Instant.ofEpochMilli(wall - 50_000L).toString(), finished.endedAt)
    }

    @Test fun aProcessDeathKeepsTheLastSegmentAndEndUnknown() {
        val track = tracker()
        track.pause(wall + 10_000L, 11_000L)
        track.resume(wall + 20_000L, 21_000L)
        val checkpoint = track.checkpoint(wall + 25_000L, 26_000L)
        val active = LocalRecording("synthetic", "合成录音", "course", "synthetic.m4a",
            track.durationMs(26_000L), wall, recordingTimeline = checkpoint)
        val recovered = active.afterInterruptedCapture()
        assertEquals(LocalRecording.STATUS_FAILED, recovered.status)
        val timing = recovered.recordingTimeline!!
        assertTrue(timing.interrupted)
        assertNull(timing.endedAt)
        assertNull(timing.deviceEndedAtMs)
        assertEquals(10_000L, timing.segments.first().audioEndMs)
        assertEquals(10_000L, timing.segments.last().audioStartMs)
        assertNull(timing.segments.last().endedAt)
        assertNull(timing.segments.last().audioEndMs)
    }

    @Test fun anObservedSystemStopCanMarkAnInterruptedButKnownEnd() {
        val track = tracker()
        val finished = track.finish(wall + 20_000L, 21_000L, interrupted = true)
        assertTrue(finished.interrupted)
        assertEquals(Instant.ofEpochMilli(wall + 20_000L).toString(), finished.endedAt)
        assertEquals(20_000L, finished.segments.single().audioEndMs)
    }

    @Test fun oldRecordingsStayUnknownAndProtocolRetainsMillisecondObservations() {
        val old = Json.decodeFromString<LocalRecording>("""{"id":"old","title":"旧录音","content_type":"course","file_path":"old.m4a","duration_ms":60000,"created_at_ms":1}""")
        assertNull(old.recordingTimeline)
        assertNull(old.afterInterruptedCapture().recordingTimeline)
        val finished = tracker().finish(wall + 123L, 1_123L, interrupted = false)
        val request = RecordingCreateRequest("合成录音", "course", "synthetic.m4a", 1L,
            "0".repeat(64), 0.123, "synthetic", finished)
        val json = Json.encodeToString(request)
        val wire = Json.parseToJsonElement(json).jsonObject
        assertTrue(wire.containsKey("recording_timeline"))
        assertTrue(wire.getValue("recording_timeline").jsonObject.containsKey("device_started_at_ms"))
        assertEquals(finished, Json.decodeFromString<RecordingTimeline>(
            wire.getValue("recording_timeline").toString()))
    }
}
