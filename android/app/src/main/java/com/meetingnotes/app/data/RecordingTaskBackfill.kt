package com.meetingnotes.app.data

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
data class RecordingTaskBackfillResult(
    @SerialName("recording_id") val recordingId: String,
    @SerialName("note_id") val noteId: String,
    val created: Int,
    @SerialName("profile_revision") val profileRevision: Int,
    val idempotent: Boolean = true,
)
