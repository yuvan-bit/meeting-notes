package com.meetingnotes.app.data

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import java.security.MessageDigest

@Serializable
data class NoteHighlight(
    @SerialName("highlight_id") val highlightId: String,
    val revision: String, val start: Int, val end: Int, val quote: String,
    val prefix: String = "", val suffix: String = "", val source: String = "manual",
    val stale: Boolean = false, val deleted: Boolean = false,
)

@Serializable
data class NotePhoto(
    @SerialName("photo_id") val photoId: String,
    @SerialName("image_id") val imageId: String,
    val width: Int = 0, val height: Int = 0, val caption: String = "",
)

@Serializable
data class NoteEnhancements(
    val revision: String,
    @SerialName("ai_available") val aiAvailable: Boolean = false,
    @SerialName("generation_state") val generationState: String = "not_started",
    val highlights: List<NoteHighlight> = emptyList(), val photos: List<NotePhoto> = emptyList(),
)

@Serializable
data class NoteQuestionResult(
    @SerialName("question_id") val questionId: String,
    val state: String, val answer: String = "", val citations: List<String> = emptyList(),
)

@Serializable
data class NoteQuestionHistoryItem(
    @SerialName("question_id") val questionId: String,
    @SerialName("highlight_id") val highlightId: String,
    val revision: String,
    val question: String,
    val state: String,
    val answer: String = "",
    val citations: List<String> = emptyList(),
    @SerialName("created_at") val createdAt: String = "",
    val stale: Boolean = false,
)

@Serializable
data class NoteQuestionHistoryPage(
    @SerialName("current_revision") val currentRevision: String,
    @SerialName("highlight_deleted") val highlightDeleted: Boolean = false,
    val items: List<NoteQuestionHistoryItem> = emptyList(),
    @SerialName("has_more") val hasMore: Boolean = false,
    @SerialName("next_cursor") val nextCursor: String? = null,
)

@Serializable
data class NoteLearningDraft(
    @SerialName("highlight_id") val highlightId: String = "",
    val revision: String = "", val question: String = "", val requestId: String = "",
    val answer: NoteQuestionResult? = null, val manualQuote: String = "",
    val pendingPhotoFile: String = "", val pendingPhotoUploadId: String = "",
)

/** Kotlin indices are UTF-16; the wire protocol uses Unicode code points. */
fun noteCodePointOffset(text: String, utf16Offset: Int): Int =
    text.codePointCount(0, utf16Offset.coerceIn(0, text.length))

fun noteUtf16Offset(text: String, codePointOffset: Int): Int =
    text.offsetByCodePoints(0, codePointOffset.coerceIn(0, text.codePointCount(0, text.length)))

fun noteTextRevision(text: String): String = MessageDigest.getInstance("SHA-256")
    .digest(text.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }

fun findNoteQuotePositions(text: String, quote: String, limit: Int = 20): List<Int> {
    if (quote.isBlank() || quote.codePointCount(0, quote.length) > 500) return emptyList()
    val result = mutableListOf<Int>()
    var at = text.indexOf(quote)
    while (at >= 0 && result.size < limit) {
        result += at
        at = text.indexOf(quote, at + 1)
    }
    return result
}
