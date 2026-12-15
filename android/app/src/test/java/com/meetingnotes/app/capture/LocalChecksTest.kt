package com.meetingnotes.app.capture

import com.meetingnotes.app.data.chat.*
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Test

class LocalChecksTest {
    private fun message(id: String, title: String = "群") = CapturedMessage(id, "wechat", title,
        text = "测试", capturedAt = "2026-12-15T01:00:00Z")
    private val a = message("a")
    private val b = message("b")
    private val c = message("c", "别的群")
    private val state = CaptureBufferState(items = listOf(a, b, c), localPending = setOf("a", "b", "c"))

    @Test fun crashBeforeCheckingKeepsMessagesUntilAcknowledgement() {
        val metadata = Json.encodeToString(state.copy(items = emptyList()))
        val restored = Json.decodeFromString<CaptureBufferState>(metadata).copy(items = state.items)
        assertTrue(restored.uploadable().isEmpty())
        val done = restored.finishLocal(restored.checkedInOrder {})
        assertEquals(state.items, done.uploadable())
        assertEquals(3, done.localChecked)
        assertTrue(done.checkedInOrder { fail() }.isEmpty())
        assertEquals(done, done.finishLocal(setOf("a")))
    }

    @Test fun noReplayOfAlreadyHandledLegacyOrCaptureOnlyItems() {
        val legacy = Json.decodeFromString<CaptureBufferState>("""{"version":2}""").copy(items = listOf(a))
        assertEquals(listOf(a), legacy.uploadable())
        assertTrue(legacy.checkedInOrder { fail() }.isEmpty())
    }

    @Test fun incompleteOriginalBlocksCorrectionOnlyInSameChat() {
        val evaluated = mutableListOf<String>()
        val checked = state.checkedInOrder {
            evaluated.add(it.clientMsgId)
            if (it == a) error("storage failure")
        }
        val retry = state.finishLocal(checked)
        assertEquals(listOf("a", "c"), evaluated)
        assertEquals(listOf(c), retry.uploadable())
        assertEquals(1, retry.failures)
        val final = retry.finishLocal(retry.checkedInOrder { evaluated.add(it.clientMsgId) })
        assertEquals(listOf("a", "c", "a", "b"), evaluated)
        assertEquals(3, final.localChecked)
    }

    @Test fun pruningDoesNotLeaveDanglingWork() {
        val partial = state.copy(items = listOf(c)).trimLocalPending()
        assertEquals(setOf("c"), partial.localPending)
        assertTrue(partial.copy(items = emptyList()).trimLocalPending().localPending.isEmpty())
    }
}
