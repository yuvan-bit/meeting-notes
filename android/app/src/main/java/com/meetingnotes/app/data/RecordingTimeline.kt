package com.meetingnotes.app.data

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** Device observations; these timestamps have not been corrected by a server clock. */
@Serializable
data class RecordingTimeline(
    val version: Int = 1,
    @SerialName("started_at") val startedAt: String,
    @SerialName("ended_at") val endedAt: String? = null,
    @SerialName("device_started_at_ms") val deviceStartedAtMs: Long,
    @SerialName("device_ended_at_ms") val deviceEndedAtMs: Long? = null,
    val timezone: String,
    @SerialName("clock_status") val clockStatus: String = "device_unverified",
    val interrupted: Boolean = false,
    val segments: List<RecordingSegment> = emptyList(),
    @SerialName("clock_anchor") val clockAnchor: RecordingClockAnchor? = null,
)

/** Offsets use the monotonic capture clock, rather than encoded sample positions. */
@Serializable
data class RecordingSegment(
    @SerialName("started_at") val startedAt: String,
    @SerialName("ended_at") val endedAt: String? = null,
    @SerialName("audio_start_ms") val audioStartMs: Long,
    @SerialName("audio_end_ms") val audioEndMs: Long? = null,
)

internal fun LocalRecording.afterInterruptedCapture(): LocalRecording = copy(
    status = LocalRecording.STATUS_FAILED,
    error = "录音异常结束，结束时间未知，请检查录音后重试上传",
    recordingTimeline = recordingTimeline?.copy(
        endedAt = null, deviceEndedAtMs = null, interrupted = true,
    ),
)
