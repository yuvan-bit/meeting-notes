package com.meetingnotes.app.course

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

internal data class TimetableExportRequest(
    val term: Semester,
    val week: Int,
    val title: String,
)

private data class ExportInk(val paper: Int, val ink: Int, val accent: Int)

private val exportInks = listOf(
    ExportInk(paper = 0xFFF1E1D6.toInt(), ink = 0xFF4B2D20.toInt(), accent = 0xFF80513D.toInt()),
    ExportInk(paper = 0xFFDCE8DD.toInt(), ink = 0xFF12342D.toInt(), accent = 0xFF163C35.toInt()),
    ExportInk(paper = 0xFFF0E4C8.toInt(), ink = 0xFF453311.toInt(), accent = 0xFF78612F.toInt()),
    ExportInk(paper = 0xFFDDE7F0.toInt(), ink = 0xFF1B3447.toInt(), accent = 0xFF3C6382.toInt()),
    ExportInk(paper = 0xFFEADFF0.toInt(), ink = 0xFF3B2547.toInt(), accent = 0xFF6B4C7A.toInt()),
    ExportInk(paper = 0xFFF5D9D2.toInt(), ink = 0xFF4E1F16.toInt(), accent = 0xFFA34A36.toInt()),
    ExportInk(paper = 0xFFDDEBEA.toInt(), ink = 0xFF123B38.toInt(), accent = 0xFF2A746B.toInt()),
    ExportInk(paper = 0xFFE9E4D4.toInt(), ink = 0xFF33302A.toInt(), accent = 0xFF5F5748.toInt()),
)

private data class ExportCard(
    val time: String,
    val titleLines: List<String>,
    val metaLines: List<String>,
    val height: Int,
    val ink: ExportInk,
)

private class ExportText(private val paint: Paint) {
    val lineHeight: Int = (paint.fontMetrics.descent - paint.fontMetrics.ascent + paint.fontMetrics.leading).toInt().coerceAtLeast(1)
    val baseline: Float = -paint.fontMetrics.ascent

    fun wrap(text: String, maxWidth: Float, maxLines: Int = Int.MAX_VALUE): List<String> {
        val value = text.trim()
        if (value.isEmpty()) return emptyList()
        val lines = mutableListOf<String>()
        var remaining = value
        while (remaining.isNotEmpty() && lines.size < maxLines) {
            val count = paint.breakText(remaining, true, maxWidth, null).coerceAtLeast(1)
            lines += remaining.take(count)
            remaining = remaining.drop(count)
        }
        if (remaining.isNotEmpty() && lines.isNotEmpty()) {
            var last = lines.last()
            while (last.isNotEmpty() && paint.measureText(last + "…") > maxWidth) last = last.dropLast(1)
            lines[lines.lastIndex] = last + "…"
        }
        return lines
    }
}

private fun paint(size: Float, color: Int, bold: Boolean = false, mono: Boolean = false): Paint =
    Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = size
        this.color = color
        typeface = Typeface.create(if (mono) "monospace" else "sans-serif", if (bold) Typeface.BOLD else Typeface.NORMAL)
    }

private fun lessonTime(lesson: Lesson): String = when {
    lesson.hasClockTime -> "${lesson.start}–${lesson.end}"
    lesson.periodStart != null && lesson.periodEnd != null -> "第${lesson.periodStart}–${lesson.periodEnd}节"
    else -> listOf(lesson.start, lesson.end).filter { it.isNotBlank() }.joinToString("–").ifBlank { "时间待定" }
}

internal fun renderWeekTimetable(request: TimetableExportRequest, today: LocalDate = LocalDate.now()): Bitmap {
    val term = request.term
    val week = request.week.coerceIn(1, term.weeks)
    val weekDays = term.daysForWeek(week)
    val hasWeekend = weekDays.drop(5).any { it.lessons.isNotEmpty() }
    val days = if (hasWeekend) weekDays else weekDays.take(5)

    val width = if (days.size > 5) 1800 else 1320
    val margin = 48
    val gap = 14
    val colWidth = (width - margin * 2 - gap * (days.size - 1)) / days.size
    val headerBottom = 232
    val weekdayTop = headerBottom
    val weekdayHeight = 90
    val columnsTop = weekdayTop + weekdayHeight
    val columnPad = 8
    val cardWidth = colWidth - columnPad * 2

    val inkMain = 0xFF202923.toInt()
    val inkMuted = 0xFF5F675F.toInt()
    val primary = 0xFF163C35.toInt()
    val background = 0xFFF5F1E8.toInt()
    val panel = 0xFFFAF7F0.toInt()

    val titlePaint = paint(38f, inkMain, bold = true)
    val titleText = ExportText(titlePaint)
    val timePaint = paint(24f, primary, bold = true)
    val timeText = ExportText(timePaint)
    val metaPaint = paint(22f, inkMuted)
    val metaText = ExportText(metaPaint)
    val textWidth = cardWidth - 34f

    val distinctTitles = term.rows.map { it.title }.distinct().sorted()
    val palettes = distinctTitles.associateWith { title ->
        exportInks[(distinctTitles.indexOf(title).coerceAtLeast(0)) % exportInks.size]
    }

    val columns = days.map { day ->
        day.lessons.map { lesson ->
            val ink = palettes[lesson.title] ?: exportInks.first()
            val titleLines = titleText.wrap(lesson.title, textWidth, maxLines = 4)
            val meta = listOf(lesson.location.trim(), lesson.teacher.trim()).filter { it.isNotEmpty() }.joinToString(" · ")
            val metaLines = metaText.wrap(meta, textWidth, maxLines = 2)
            val metaHeight = if (metaLines.isNotEmpty()) 6 + metaLines.size * metaText.lineHeight else 0
            val height = 14 + timeText.lineHeight + 6 + titleLines.size * titleText.lineHeight + metaHeight + 14
            ExportCard(
                time = lessonTime(lesson),
                titleLines = titleLines,
                metaLines = metaLines,
                height = height,
                ink = ink,
            )
        }
    }
    val columnHeights = columns.map { cards ->
        if (cards.isEmpty()) 140 else cards.sumOf { it.height } + 12 * (cards.size - 1) + 16
    }
    val maxColumnHeight = columnHeights.maxOrNull()?.coerceAtLeast(140) ?: 140
    val footerTop = columnsTop + maxColumnHeight + 26
    val height = footerTop + 64

    val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bitmap)
    canvas.drawColor(background)

    val brandPaint = paint(26f, primary, bold = true)
    canvas.drawText("聆序 · 周课表", margin.toFloat(), 70f, brandPaint)

    val bigTitlePaint = paint(86f, inkMain, bold = true)
    canvas.drawText("第 $week 周", margin.toFloat(), 164f, bigTitlePaint)

    val dateRange = DateTimeFormatter.ofPattern("M月d日", Locale.SIMPLIFIED_CHINESE)
    val range = "${weekDays.first().date.format(dateRange)} – ${weekDays.last().date.format(dateRange)}"
    val rangePaint = paint(32f, inkMuted)
    rangePaint.textAlign = Paint.Align.RIGHT
    canvas.drawText(range, (width - margin).toFloat(), 150f, rangePaint)

    val subtitlePaint = paint(26f, inkMuted)
    val subtitle = request.title.ifBlank { "学期课表" }
    val subtitleTrimmed = if (subtitlePaint.measureText(subtitle) > width - margin * 2f) {
        var value = subtitle
        while (value.isNotEmpty() && subtitlePaint.measureText(value + "…") > width - margin * 2f) value = value.dropLast(1)
        value + "…"
    } else subtitle
    canvas.drawText(subtitleTrimmed, margin.toFloat(), 204f, subtitlePaint)

    val dividerPaint = paint(2f, 0xFFD8D3C8.toInt())
    canvas.drawRect(margin.toFloat(), headerBottom.toFloat(), (width - margin).toFloat(), headerBottom + 2f, dividerPaint)

    val weekdayPaint = paint(32f, inkMain, bold = true)
    val datePaint = paint(27f, inkMuted)
    weekdayPaint.textAlign = Paint.Align.CENTER
    datePaint.textAlign = Paint.Align.CENTER

    val panelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = panel }
    val columnRadius = 22f
    val centerXs = days.indices.map { index -> margin + index * (colWidth + gap) + colWidth / 2f }

    days.forEachIndexed { index, day ->
        val left = (centerXs[index] - colWidth / 2f)
        val right = left + colWidth
        canvas.drawRoundRect(left + columnPad, columnsTop - 4f, right - columnPad, columnsTop + maxColumnHeight + 4f, columnRadius, columnRadius, panelPaint)
        val cx = centerXs[index]
        val isToday = today == day.date
        canvas.drawText("周${weekdayName(day.date)}", cx, weekdayTop + 34f, weekdayPaint)
        val dateLabel = "${day.date.monthValue}.${day.date.dayOfMonth.toString().padStart(2, '0')}"
        if (isToday) {
            val pillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = primary }
            canvas.drawRoundRect(cx - 48f, weekdayTop + 46f, cx + 48f, weekdayTop + 82f, 18f, 18f, pillPaint)
            val todayPaint = paint(26f, 0xFFFFFCF6.toInt(), bold = true).apply { textAlign = Paint.Align.CENTER }
            canvas.drawText(dateLabel, cx, weekdayTop + 73f, todayPaint)
        } else {
            canvas.drawText(dateLabel, cx, weekdayTop + 73f, datePaint)
        }
    }

    val cardPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    val accentPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    val cardTitlePaint = titlePaint
    val cardTimePaint = timePaint
    val cardMetaPaint = metaPaint
    val emptyPaint = paint(26f, inkMuted).apply { textAlign = Paint.Align.CENTER }

    columns.forEachIndexed { index, cards ->
        val colLeft = margin + index * (colWidth + gap)
        val cardLeft = colLeft + columnPad
        val cardRight = cardLeft + cardWidth
        if (cards.isEmpty()) {
            canvas.drawText("无课", centerXs[index], columnsTop + 78f, emptyPaint)
            return@forEachIndexed
        }
        var y = columnsTop + 10f
        cards.forEach { card ->
            cardPaint.color = card.ink.paper
            canvas.drawRoundRect(cardLeft.toFloat(), y, cardRight.toFloat(), y + card.height, 18f, 18f, cardPaint)
            accentPaint.color = card.ink.accent
            canvas.drawRoundRect(cardLeft + 8f, y + 14f, cardLeft + 13f, y + card.height - 14f, 3f, 3f, accentPaint)

            val contentLeft = cardLeft + 24f
            var baseline = y + 14f + timeText.baseline
            cardTimePaint.color = card.ink.accent
            canvas.drawText(card.time, contentLeft, baseline, cardTimePaint)
            baseline += timeText.lineHeight - timeText.baseline + 6f
            cardTitlePaint.color = card.ink.ink
            card.titleLines.forEach { line ->
                baseline += titleText.baseline
                canvas.drawText(line, contentLeft, baseline, cardTitlePaint)
                baseline += titleText.lineHeight - titleText.baseline
            }
            if (card.metaLines.isNotEmpty()) {
                baseline += 6f + metaText.baseline - 2f
                cardMetaPaint.color = 0xFF4F544F.toInt()
                card.metaLines.forEach { line ->
                    canvas.drawText(line, contentLeft, baseline, cardMetaPaint)
                    baseline += metaText.lineHeight
                }
            }
            y += card.height + 12f
        }
    }

    val footerPaint = paint(22f, inkMuted)
    canvas.drawRect(margin.toFloat(), footerTop.toFloat(), (width - margin).toFloat(), footerTop + 2f, dividerPaint)
    canvas.drawText("由 聆序 生成", margin.toFloat(), footerTop + 42f, footerPaint)
    val exportedPaint = paint(22f, inkMuted).apply { textAlign = Paint.Align.RIGHT }
    val stamp = LocalDate.now().format(DateTimeFormatter.ofPattern("yyyy.MM.dd", Locale.SIMPLIFIED_CHINESE))
    canvas.drawText("导出日期 $stamp", (width - margin).toFloat(), footerTop + 42f, exportedPaint)
    return bitmap
}

internal fun writeTimetableCachePng(context: Context, bitmap: Bitmap, fileName: String): File {
    val safeName = fileName.replace(Regex("[^A-Za-z0-9._-]"), "_")
    val directory = File(context.cacheDir, "exports").apply { mkdirs() }
    val file = File(directory, safeName)
    FileOutputStream(file).use { output ->
        if (!bitmap.compress(Bitmap.CompressFormat.PNG, 100, output)) throw IOException("课表图片压缩失败")
    }
    return file
}

internal fun saveTimetableToGallery(context: Context, bitmap: Bitmap, displayName: String): String {
    val safeName = displayName.replace(Regex("[\\\\/:*?\"<>|]"), "_")
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
        val base = context.getExternalFilesDir(Environment.DIRECTORY_PICTURES) ?: context.filesDir
        val directory = File(base, "Lingxu").apply { mkdirs() }
        val file = File(directory, safeName)
        FileOutputStream(file).use { output ->
            if (!bitmap.compress(Bitmap.CompressFormat.PNG, 100, output)) throw IOException("课表图片保存失败")
        }
        return "已保存到：${file.absolutePath}"
    }
    val resolver = context.contentResolver
    val values = ContentValues().apply {
        put(MediaStore.Images.Media.DISPLAY_NAME, safeName)
        put(MediaStore.Images.Media.MIME_TYPE, "image/png")
        put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_PICTURES}/Lingxu")
        put(MediaStore.Images.Media.IS_PENDING, 1)
    }
    val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
        ?: throw IOException("无法创建相册文件")
    try {
        resolver.openOutputStream(uri)?.use { output ->
            if (!bitmap.compress(Bitmap.CompressFormat.PNG, 100, output)) throw IOException("课表图片保存失败")
        } ?: throw IOException("无法写入相册文件")
        val done = ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }
        resolver.update(uri, done, null, null)
    } catch (e: Exception) {
        runCatching { resolver.delete(uri, null, null) }
        throw e
    }
    return "已保存到相册：Pictures/Lingxu/$safeName"
}
