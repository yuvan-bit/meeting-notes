package com.meetingnotes.app.data

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File

class RecordingStore(context: Context) {

    private val file = File(context.filesDir, "recordings.json")
    private val atomic = android.util.AtomicFile(file)
    private val active = android.util.AtomicFile(File(context.filesDir, "active_recording.json"))
    private val json = Json { ignoreUnknownKeys = true; prettyPrint = true }
    private val _items = MutableStateFlow(load())
    val items: StateFlow<List<LocalRecording>> = _items.asStateFlow()

    @Synchronized
    fun add(recording: LocalRecording) {
        val next = listOf(recording) + _items.value.filterNot { it.id == recording.id }
        writeItems(next)
        _items.value = next
        clearActive(recording.id)
    }

    /** Kept separately so a process death cannot masquerade as a clean recording end. */
    @Synchronized
    fun checkpoint(recording: LocalRecording) = write(active, json.encodeToString(recording))

    @Synchronized
    fun clearActive(id: String) {
        if (readActive()?.id == id) active.delete()
    }

    @Synchronized
    fun get(id: String): LocalRecording? = _items.value.firstOrNull { it.id == id }

    @Synchronized
    fun markUploading(id: String) {
        update(id) { it.copy(status = LocalRecording.STATUS_UPLOADING, error = null) }
    }

    @Synchronized
    fun markServerCreated(id: String, serverRecordingId: String) {
        require(serverRecordingId.isNotBlank())
        update(id) { it.copy(serverRecordingId = serverRecordingId) }
    }

    @Synchronized
    fun markUploaded(id: String, serverRecordingId: String, jobId: String) {
        update(id) {
            it.copy(
                status = LocalRecording.STATUS_UPLOADED,
                error = null,
                serverRecordingId = serverRecordingId,
                jobId = jobId,
                // The upload carried the current local title.
                titleSyncPending = false,
            )
        }
    }

    /** Rename a recording that was not named by the user; caller decides cloud sync need. */
    @Synchronized
    fun updateAutoTitle(id: String, title: String, syncPending: Boolean) {
        update(id) {
            it.copy(title = title, titleAuto = true, titleSyncPending = syncPending)
        }
    }

    /** Record the server's authoritative title and clear the pending rename marker. */
    @Synchronized
    fun markTitleSynced(id: String, serverTitle: String, titleAuto: Boolean) {
        update(id) {
            it.copy(title = serverTitle, titleAuto = titleAuto, titleSyncPending = false)
        }
    }

    @Synchronized
    fun markFailed(id: String, message: String) {
        update(id) { it.copy(status = LocalRecording.STATUS_FAILED, error = message) }
    }

    @Synchronized
    fun markRetry(id: String, message: String) {
        update(id) {
            it.copy(status = LocalRecording.STATUS_RECORDED, error = message.ifBlank { null })
        }
    }

    private fun update(id: String, transform: (LocalRecording) -> LocalRecording) {
        val next = _items.value.map { if (it.id == id) transform(it) else it }
        writeItems(next)
        _items.value = next
    }

    private fun load(): List<LocalRecording> {
        val saved = runCatching {
            json.decodeFromString<UploadRecordingList>(atomic.openRead().bufferedReader().use { it.readText() }).items
        }.getOrElse { emptyList() }
        val interrupted = readActive() ?: return saved
        val recovered = if (saved.any { it.id == interrupted.id }) saved else
            listOf(interrupted.afterInterruptedCapture()) + saved
        // Keep the journal when persistence fails, so the next launch can recover again.
        runCatching { writeItems(recovered); active.delete() }
        return recovered
    }

    private fun readActive(): LocalRecording? = runCatching {
        json.decodeFromString<LocalRecording>(active.openRead().bufferedReader().use { it.readText() })
    }.getOrNull()

    private fun writeItems(items: List<LocalRecording>) =
        write(atomic, json.encodeToString(UploadRecordingList(items)))

    private fun write(target: android.util.AtomicFile, text: String) {
        val stream = target.startWrite()
        try {
            stream.write(text.toByteArray(Charsets.UTF_8))
            target.finishWrite(stream)
        } catch (error: Exception) {
            target.failWrite(stream)
            throw error
        }
    }
}
