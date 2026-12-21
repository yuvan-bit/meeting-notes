package com.meetingnotes.app.capture

import com.meetingnotes.app.data.chat.CapturedMessage
import com.meetingnotes.app.data.chat.ChatText
import java.util.UUID

/** Each OCR row is a separate source event, preserving table recipient/action boundaries. */
internal fun ocrMessages(origin: CapturedMessage, rows: List<String>, confidence: Double): List<CapturedMessage> =
    rows.filter { it.isNotBlank() }.take(350).mapIndexed { index, row ->
        val id = UUID.nameUUIDFromBytes("${origin.clientMsgId}:ocr:$index:$row".toByteArray()).toString()
        origin.copy(clientMsgId = id, text = row.take(NotificationParser.MAX_TEXT_CHARS),
            ocrRows = listOf(row), ocrConfidence = confidence,
            contentHash = ChatText.hash(row), fidelity = "low",
            possiblyTruncated = row.length > NotificationParser.MAX_TEXT_CHARS)
    }
