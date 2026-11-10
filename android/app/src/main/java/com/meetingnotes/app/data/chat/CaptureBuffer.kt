package com.meetingnotes.app.data.chat

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.time.Duration
import java.time.Instant

class CaptureBuffer(context: Context) {

    private val file = File(context.filesDir, "chat_capture.json")
    private val json = Json { ignoreUnknownKeys = true; prettyPrint = false }
    private val _state = MutableStateFlow(load())
    val state: StateFlow<CaptureBufferState> = _state.asStateFlow()

    @Synchronized
    fun add(messages: List<CapturedMessage>): Int {
        if (messages.isEmpty()) return 0
        val now = Instant.now()
        val pruned = prune(_state.value.items, now)
        val merged = pruned.toMutableList()
        var added = 0
        messages.forEach { message ->
            val duplicateIndex = merged.indexOfFirst { existing ->
                existing.app == message.app &&
                    existing.title == message.title &&
                    existing.contentHash == message.contentHash &&
                    withinFiveMinutes(existing.capturedAt, message.capturedAt)
            }
            if (duplicateIndex >= 0) {
                val existing = merged[duplicateIndex]
                if (fidelityRank(message.fidelity) > fidelityRank(existing.fidelity)) {
                    merged[duplicateIndex] = message
                }
            } else {
                merged += message
                added += 1
            }
        }
        val limited = merged.sortedBy { it.capturedAt }.takeLast(MAX_ITEMS)
        _state.value = _state.value.copy(
            items = limited,
            lastCaptureAt = messages.maxOfOrNull { it.capturedAt } ?: _state.value.lastCaptureAt,
        )
        persist()
        return added
    }

    @Synchronized
    fun markHidden() {
        _state.value = _state.value.copy(hiddenContent = _state.value.hiddenContent + 1)
        persist()
    }

    @Synchronized
    fun remove(clientMsgIds: Collection<String>) {
        if (clientMsgIds.isEmpty()) return
        val ids = clientMsgIds.toSet()
        _state.value = _state.value.copy(
            items = _state.value.items.filterNot { it.clientMsgId in ids }
        )
        persist()
    }

    @Synchronized
    fun clear() {
        _state.value = CaptureBufferState()
        persist()
    }

    fun pending(): List<CapturedMessage> = _state.value.items

    fun recent(limit: Int = 50): List<CapturedMessage> =
        _state.value.items.sortedByDescending { it.capturedAt }.take(limit)

    private fun load(): CaptureBufferState {
        if (!file.isFile) return CaptureBufferState()
        return runCatching {
            val state = json.decodeFromString<CaptureBufferState>(file.readText())
            state.copy(items = prune(state.items, Instant.now()))
        }.getOrElse { CaptureBufferState() }
    }

    private fun persist() {
        runCatching {
            val temp = File(file.parentFile, file.name + ".tmp")
            temp.writeText(json.encodeToString(_state.value))
            if (!temp.renameTo(file)) {
                file.delete()
                temp.renameTo(file)
            }
        }
    }

    private fun prune(items: List<CapturedMessage>, now: Instant): List<CapturedMessage> {
        val cutoff = now.minus(Duration.ofHours(24))
        return items.filter {
            runCatching { Instant.parse(it.capturedAt) >= cutoff }.getOrDefault(false)
        }.sortedBy { it.capturedAt }.takeLast(MAX_ITEMS)
    }

    private fun withinFiveMinutes(left: String, right: String): Boolean {
        return runCatching {
            val a = Instant.parse(left)
            val b = Instant.parse(right)
            Duration.between(a, b).abs() <= Duration.ofMinutes(5)
        }.getOrDefault(false)
    }

    private fun fidelityRank(value: String): Int = when (value) {
        "high" -> 2
        "medium" -> 1
        else -> 0
    }

    companion object {
        const val MAX_ITEMS = 500
    }
}
