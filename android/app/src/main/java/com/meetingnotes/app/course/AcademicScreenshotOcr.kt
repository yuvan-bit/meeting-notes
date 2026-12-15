package com.meetingnotes.app.course

import android.content.Context
import android.graphics.BitmapRegionDecoder
import android.graphics.Rect
import android.net.Uri
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

internal const val OCR_MODEL = "ocr/ch_PP-OCRv4_rec_infer.onnx"

@Suppress("DEPRECATION")
internal suspend fun recognizeAcademicScreenshot(context: Context, uri: Uri): AcademicScreenshotTable {
    require(uri.scheme == "content") { "请使用系统选择器打开图片。" }
    val job = currentCoroutineContext()
    val stream = requireNotNull(context.contentResolver.openInputStream(uri)) { "无法打开截图，请重新选择图片。" }
    val image = stream.use {
        val decoder = BitmapRegionDecoder.newInstance(it, false)
            ?: throw IllegalArgumentException("无法读取截图，请选择 JPG 或 PNG 文件。")
        try {
            val w = decoder.width
            val h = decoder.height
            val step = 384
            val pixels = IntArray(w.coerceIn(1,4096) * step)
            val image = CourseImage(w, h)
            for (y in 0 until h step step) {
                job.ensureActive()
                val rows = minOf(step, h-y)
                val bitmap = requireNotNull(decoder.decodeRegion(Rect(0, y, w, y+rows), null))
                try {
                    bitmap.getPixels(pixels, 0, w, 0, 0, w, rows)
                    image.put(y, pixels, rows)
                } finally { bitmap.recycle() }
            }
            image
        } finally { decoder.recycle() }
    }
    job.ensureActive()
    return AcademicTextRecognizer(context.assets.open(OCR_MODEL).use { it.readBytes() }, context.assets.open("ocr/characters.txt").bufferedReader().use { it.readText() }).use { reader ->
        readAcademicGrid(image) { l, t, r, b ->
            job.ensureActive()
            reader.read(image, l, t, r, b)
        }
    }
}
