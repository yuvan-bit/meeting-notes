package com.meetingnotes.app.capture

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.net.Uri
import com.meetingnotes.app.course.AcademicTextRecognizer
import com.meetingnotes.app.course.CourseImage
import com.meetingnotes.app.course.OCR_MODEL
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

internal data class ChatImageText(val rows: List<String>, val confidence: Double, val warnings: List<String>) {
    val text get() = rows.joinToString("\n")
}

internal suspend fun recognizeChatImage(context: Context, uri: Uri): ChatImageText {
    require(uri.scheme == "content") { "请从系统选择器或分享入口选择图片。" }
    val bytes = context.contentResolver.openInputStream(uri)?.use { stream ->
        val output = java.io.ByteArrayOutputStream()
        val buffer = ByteArray(16 * 1024)
        while (output.size() <= 20 * 1024 * 1024) {
            val count = stream.read(buffer)
            if (count < 0) break
            output.write(buffer, 0, count)
        }
        output.toByteArray()
    }
        ?: throw IllegalArgumentException("无法读取图片，请重新选择。")
    require(bytes.size <= 20 * 1024 * 1024) { "图片超过 20 MiB，请裁剪后再导入。" }
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
    require(bounds.outWidth > 0 && bounds.outHeight > 0 &&
        bounds.outWidth.toLong() * bounds.outHeight <= 40_000_000) { "图片损坏或像素过大，请裁剪后重试。" }
    var sample = 1
    while (bounds.outWidth / sample > 2048 || bounds.outHeight / sample > 12000 ||
        bounds.outWidth.toLong() * bounds.outHeight / sample / sample > 12_000_000) sample *= 2
    val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })
        ?: throw IllegalArgumentException("无法解码图片。")
    return try { recognizeChatBitmap(context, bitmap) } finally { bitmap.recycle() }
}

internal suspend fun recognizeChatBitmap(context: Context, bitmap: Bitmap): ChatImageText {
    require(bitmap.width.toLong() * bitmap.height <= 16_000_000) { "图片过大，请裁剪后再识别。" }
    val width = maxOf(380, bitmap.width)
    val height = maxOf(240, bitmap.height)
    require(width <= 4096 && height <= 16000) { "图片过大，请裁剪后再识别。" }
    val rendered = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
    val image = CourseImage(width, height)
    try {
        Canvas(rendered).apply { drawColor(Color.WHITE); drawBitmap(bitmap, 0f, 0f, null) }
        val pixels = IntArray(width * height)
        rendered.getPixels(pixels, 0, width, 0, 0, width, height)
        // Normalize dark chat bubbles to black text on a white background.
        for (y in 0 until height) {
            val levels = (0 until width step maxOf(1, width / 31)).map { x ->
                val color = pixels[y * width + x]
                (Color.red(color) * 3 + Color.green(color) * 6 + Color.blue(color)) / 10
            }.sorted()
            val dark = levels[levels.size / 2] < 100
            for (x in 0 until width) {
                val offset = y * width + x
                val color = pixels[offset]
                val value = (Color.red(color) * 3 + Color.green(color) * 6 + Color.blue(color)) / 10
                val normalized = if (dark) 255 - value else value
                pixels[offset] = Color.rgb(normalized, normalized, normalized)
            }
        }
        image.put(0, pixels, height)
    } finally { rendered.recycle() }
    val job = currentCoroutineContext()
    job.ensureActive()
    return AcademicTextRecognizer(context.assets.open(OCR_MODEL).use { it.readBytes() },
        context.assets.open("ocr/characters.txt").bufferedReader().use { it.readText() }).use { reader ->
        recognizeChatRaster(image, reader) { job.ensureActive() }
    }
}
