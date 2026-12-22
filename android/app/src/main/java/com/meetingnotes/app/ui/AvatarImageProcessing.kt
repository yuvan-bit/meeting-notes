package com.meetingnotes.app.ui

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.media.ExifInterface
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream

/** Decodes picked/generated avatar bitmaps and encodes freely cropped square avatars. */
internal object AvatarImageProcessing {
    const val MAX_SOURCE_PIXELS = 20_000_000L
    const val CROP_MAX_DIMENSION = 2048
    const val OUTPUT_AVATAR_PX = 512
    const val JPEG_QUALITY = 90

    /** Decode with EXIF orientation applied and downsample so crop gestures stay responsive. */
    fun loadForCrop(raw: ByteArray): Bitmap {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(raw, 0, raw.size, bounds)
        require(
            bounds.outWidth > 0 && bounds.outHeight > 0 &&
                bounds.outWidth.toLong() * bounds.outHeight <= MAX_SOURCE_PIXELS
        ) {
            "图片无法读取或像素过大，请换一张图片"
        }
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / sample > CROP_MAX_DIMENSION) sample *= 2
        val decoded = BitmapFactory.decodeByteArray(
            raw,
            0,
            raw.size,
            BitmapFactory.Options().apply {
                inSampleSize = sample
                inPreferredConfig = Bitmap.Config.ARGB_8888
            },
        ) ?: throw IllegalArgumentException("图片无法读取，请换一张图片")
        val orientation = runCatching {
            ExifInterface(ByteArrayInputStream(raw)).getAttributeInt(
                ExifInterface.TAG_ORIENTATION,
                ExifInterface.ORIENTATION_NORMAL,
            )
        }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)
        return applyOrientation(decoded, orientation)
    }

    /** Crop the chosen square from the displayed bitmap and encode it as a bounded JPEG. */
    fun encodeCroppedAvatar(bitmap: Bitmap, source: AvatarCropRect): ByteArray {
        val left = source.left.coerceIn(0f, maxOf(0f, bitmap.width - 1f))
        val top = source.top.coerceIn(0f, maxOf(0f, bitmap.height - 1f))
        val right = (left + source.width).coerceAtMost(bitmap.width.toFloat())
        val bottom = (top + source.height).coerceAtMost(bitmap.height.toFloat())
        require(right - left > 0.5f && bottom - top > 0.5f) { "裁切范围无效，请重新调整" }
        val x = left.toInt().coerceIn(0, bitmap.width - 1)
        val y = top.toInt().coerceIn(0, bitmap.height - 1)
        val width = (right - x).toInt().coerceIn(1, bitmap.width - x)
        val height = (bottom - y).toInt().coerceIn(1, bitmap.height - y)
        val cropped = Bitmap.createBitmap(bitmap, x, y, width, height)
        val output = Bitmap.createBitmap(OUTPUT_AVATAR_PX, OUTPUT_AVATAR_PX, Bitmap.Config.ARGB_8888)
        try {
            val canvas = Canvas(output)
            canvas.drawColor(Color.WHITE)
            val paint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG or Paint.DITHER_FLAG)
            canvas.drawBitmap(
                cropped,
                Matrix().apply {
                    setRectToRect(
                        RectF(0f, 0f, width.toFloat(), height.toFloat()),
                        RectF(0f, 0f, OUTPUT_AVATAR_PX.toFloat(), OUTPUT_AVATAR_PX.toFloat()),
                        Matrix.ScaleToFit.FILL,
                    )
                },
                paint,
            )
            val stream = ByteArrayOutputStream()
            check(output.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, stream)) { "头像压缩失败，请重试" }
            return stream.toByteArray()
        } finally {
            output.recycle()
            if (cropped !== bitmap) cropped.recycle()
        }
    }

    private fun applyOrientation(source: Bitmap, orientation: Int): Bitmap {
        val matrix = Matrix()
        when (orientation) {
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.setScale(-1f, 1f)
            ExifInterface.ORIENTATION_ROTATE_180 -> matrix.setRotate(180f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> matrix.setScale(1f, -1f)
            ExifInterface.ORIENTATION_TRANSPOSE -> {
                matrix.setRotate(90f)
                matrix.postScale(-1f, 1f)
            }
            ExifInterface.ORIENTATION_ROTATE_90 -> matrix.setRotate(90f)
            ExifInterface.ORIENTATION_TRANSVERSE -> {
                matrix.setRotate(-90f)
                matrix.postScale(-1f, 1f)
            }
            ExifInterface.ORIENTATION_ROTATE_270 -> matrix.setRotate(270f)
            else -> return source
        }
        val rotated = Bitmap.createBitmap(source, 0, 0, source.width, source.height, matrix, true)
        if (rotated !== source) source.recycle()
        return rotated
    }
}
