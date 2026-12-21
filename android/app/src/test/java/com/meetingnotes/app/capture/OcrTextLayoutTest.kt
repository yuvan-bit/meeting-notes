package com.meetingnotes.app.capture

import org.junit.Assert.*
import org.junit.Test

class OcrTextLayoutTest {
    @Test fun detectsSeparateRowsAndCellsInReadingOrderDespiteTableRules() {
        val w = 200
        val h = 160
        val rows = detectOcrRows(w, h) { x, y ->
            x in listOf(0, 60, 100, 199) || y in listOf(0, 40, 80, 120, 159) ||
                (y in 15..29 && x in 15..35) || (y in 15..29 && x in 125..175) ||
                (y in 55..69 && x in 15..35) || (y in 55..69 && x in 125..175)
        }
        assertEquals(2, rows.size)
        assertEquals(2, rows[0].boxes.size)
        assertTrue(rows[0].boxes[0].left < rows[0].boxes[1].left)
        assertTrue(rows[0].boxes[0].top < rows[1].boxes[0].top)
    }

    @Test fun blankImageDoesNotFabricateTextRegions() {
        assertTrue(detectOcrRows(100, 100) { _, _ -> false }.isEmpty())
    }
}
