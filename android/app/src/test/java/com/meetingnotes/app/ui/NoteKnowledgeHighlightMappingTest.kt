package com.meetingnotes.app.ui

import com.meetingnotes.app.data.NoteHighlight
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class NoteKnowledgeHighlightMappingTest {
    @Test fun mapsUniqueHighlightAfterNonBmpTextByCodePointOffset() {
        val raw = "🧠核心概念"
        val highlight = NoteHighlight("hl-1", "rev", start = 1, end = 3, quote = "核心")

        assertEquals(6 to 8, mapKnowledgeHighlightRange(raw, "前置 🧠 核心 后置", highlight, "核心"))
    }

    @Test fun mapsMatchingRepeatedQuoteByItsSourceOccurrence() {
        val raw = "知识点A知识点"
        val highlight = NoteHighlight("hl-2", "rev", start = 4, end = 7, quote = "知识点")

        assertEquals(4 to 7, mapKnowledgeHighlightRange(raw, raw, highlight, "知识点"))
    }

    @Test fun rejectsAmbiguousMarkdownOccurrenceCount() {
        val highlight = NoteHighlight("hl-3", "rev", start = 0, end = 2, quote = "概念")

        assertNull(mapKnowledgeHighlightRange("概念概念", "概念", highlight, "概念"))
    }
}
