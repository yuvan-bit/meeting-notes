package com.meetingnotes.app.capture

import kotlin.math.max

internal data class OcrBox(val left: Int, val top: Int, val right: Int, val bottom: Int)
internal data class OcrRow(val boxes: List<OcrBox>)

/** Bounded projection detector for upright screenshots and printed lists. No OCR on missing images. */
internal fun detectOcrRows(width: Int, height: Int, ink: (Int, Int) -> Boolean): List<OcrRow> {
    require(width in 1..4096 && height in 1..16000 && width.toLong() * height <= 16_000_000)
    val verticalLines = BooleanArray(width) { x ->
        var longest = 0
        var length = 0
        for (y in 0 until height) {
            length = if (ink(x, y)) length + 1 else 0
            longest = maxOf(longest, length)
        }
        longest >= maxOf(30, (height * .35).toInt())
    }
    val hits = IntArray(height) { y -> (0 until width).count { x -> !verticalLines[x] && ink(x, y) } }
    val horizontalRules = BooleanArray(height) { hits[it] > width * .72 }
    fun runs(from: Int, until: Int, gap: Int, match: (Int) -> Boolean): List<IntRange> {
        val result = mutableListOf<IntRange>()
        var begin = -1
        var end = -1
        for (at in from until until) if (match(at)) {
            if (begin >= 0 && at - end > gap + 1) { result += begin..end; begin = -1 }
            if (begin < 0) begin = at
            end = at
        }
        if (begin >= 0) result += begin..end
        return result
    }
    val bands = runs(0, height, 2) { !horizontalRules[it] && hits[it] >= max(2, width / 650) }
        .filter { it.count() in 5..180 }
    return bands.mapNotNull { band ->
        val top = maxOf(0, band.first - 2)
        val bottom = minOf(height, band.last + 3)
        val columns = IntArray(width) { x -> if (verticalLines[x]) 0 else (band.first..band.last).count { y -> ink(x, y) } }
        // Remove true table borders extending well beyond the glyph band. Character strokes
        // do not extend 2x the text height above and below their own line.
        val verticalRules = BooleanArray(width) { x ->
            val from = maxOf(0, band.first - band.count())
            val to = minOf(height, band.last + band.count() + 1)
            columns[x] >= band.count() * .9 && (from until to).count { y -> ink(x, y) } > (to - from) * .85
        }
        val cells = runs(0, width, max(8, band.count())) { columns[it] >= 1 && !verticalRules[it] }
            .filter { it.count() >= 3 }
        if (cells.isEmpty()) null else OcrRow(cells.flatMap { cell ->
            // The recognizer has a fixed maximum aspect ratio. Split at cell boundaries first;
            // a very long unbroken line is tiled and its confidence reduced by the caller.
            val tile = max(48, band.count() * 20)
            (cell.first..cell.last step tile).map { left ->
                OcrBox(maxOf(0, left - 2), top, minOf(width, cell.last + 3, left + tile), bottom)
            }
        })
    }.also { require(it.size <= 350) { "图片文字过多，请分区域导入。" } }
}
