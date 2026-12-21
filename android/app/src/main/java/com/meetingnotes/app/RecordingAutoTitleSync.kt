package com.meetingnotes.app

import com.meetingnotes.app.course.RecordingAutoTitle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Keeps automatic recording titles aligned with the local timetable and lets
 * already-uploaded recordings catch up on the server. Runs only on IO, never
 * overwrites a title the user typed, and retries failed server renames on the
 * next pass through [titleSyncPending].
 */
internal object RecordingAutoTitleSync {
    private val mutex = Mutex()

    suspend fun run(container: AppContainer) = mutex.withLock {
        withContext(Dispatchers.IO) {
            val snapshot = runCatching { container.semesterLocalStore.readCurrent().snapshot }.getOrNull()
            val semester = snapshot?.semester
            val timezone = snapshot?.timezone
            for (recording in container.recordings.items.value) {
                if (!RecordingAutoTitle.isManaged(recording.title, recording.titleAuto)) continue
                val next = RecordingAutoTitle.titleFor(recording.createdAtMs, semester, timezone)
                if (next != recording.title) {
                    container.recordings.updateAutoTitle(
                        recording.id, next, syncPending = !recording.serverRecordingId.isNullOrBlank(),
                    )
                }
            }
            if (!container.settings.isPaired) return@withContext
            for (recording in container.recordings.items.value) {
                if (!recording.titleSyncPending) continue
                val serverId = recording.serverRecordingId ?: continue
                val result = runCatching {
                    container.api.updateRecordingAutoTitle(serverId, recording.title)
                }.getOrNull() ?: continue
                val returned = result.title.trim()
                if (returned.isNotEmpty() && returned != recording.title) {
                    // The server kept a manual title; respect it locally as well.
                    container.recordings.markTitleSynced(recording.id, returned, titleAuto = false)
                } else {
                    container.recordings.markTitleSynced(recording.id, recording.title, titleAuto = true)
                }
            }
        }
    }
}
