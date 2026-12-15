package com.meetingnotes.app.data.chat

internal fun CaptureBufferState.trimLocalPending() = copy(
    localPending = localPending.intersect(items.mapTo(HashSet()) { it.clientMsgId }),
)

internal fun CaptureBufferState.uploadable() = items.filterNot { it.clientMsgId in localPending }

// A failed original must be retried before its correction, without blocking other chats.
internal fun CaptureBufferState.checkedInOrder(evaluate: (CapturedMessage) -> Unit): Set<String> {
    val blocked = mutableSetOf<Pair<String, String>>()
    val checked = mutableSetOf<String>()
    for (message in items) {
        if (message.clientMsgId !in localPending) continue
        val source = message.app to ChatText.key(message.title)
        if (source in blocked) continue
        try {
            evaluate(message)
            checked += message.clientMsgId
        } catch (e: java.util.concurrent.CancellationException) {
            throw e
        } catch (_: Exception) {
            blocked += source
        }
    }
    return checked
}

internal fun CaptureBufferState.finishLocal(checked: Set<String>): CaptureBufferState {
    val remaining = localPending - checked
    return copy(localPending = remaining, localChecked = localChecked + localPending.size - remaining.size,
        failures = failures + if (remaining.isEmpty()) 0 else 1)
}
