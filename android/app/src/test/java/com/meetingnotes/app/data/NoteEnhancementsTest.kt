package com.meetingnotes.app.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class NoteEnhancementsTest {
    @Test fun unicodeAnchorsRoundTripAcrossEmojiBeforeAndInsideSelection() {
        val text = "课前😀\n定义：向量😀具有方向与大小。"
        val start = text.indexOf("向量")
        val end = text.length
        val wireStart = noteCodePointOffset(text, start)
        val wireEnd = noteCodePointOffset(text, end)
        assertEquals(start, noteUtf16Offset(text, wireStart))
        assertEquals(end, noteUtf16Offset(text, wireEnd))
        assertEquals("向量😀具有方向与大小。", text.substring(noteUtf16Offset(text, wireStart), noteUtf16Offset(text, wireEnd)))
    }
    @Test fun repeatedQuotesReturnSeparatePositionsInsteadOfSilentlySelectingFirst() {
        assertEquals(listOf(0, 4), findNoteQuotePositions("公式甲。公式甲。", "公式甲"))
        assertTrue(findNoteQuotePositions("公式甲", "公式乙").isEmpty())
        assertTrue(findNoteQuotePositions("公式甲", "").isEmpty())
    }
}
