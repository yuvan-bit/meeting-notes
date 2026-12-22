package com.meetingnotes.app.ui

/** User-adjustable crop state: zoom relative to a full-cover square, plus pan in viewport pixels. */
internal data class AvatarCropTransform(
    val zoom: Float = MIN_ZOOM,
    val panX: Float = 0f,
    val panY: Float = 0f,
) {
    companion object {
        const val MIN_ZOOM = 1f
        const val MAX_ZOOM = 4f
    }
}

/** Region of the source bitmap (pixels) that fills the square avatar viewport. */
internal data class AvatarCropRect(
    val left: Float,
    val top: Float,
    val width: Float,
    val height: Float,
)

/** Pure geometry for the interactive avatar cropper so it can be JVM unit-tested. */
internal object AvatarCropMath {
    /** Scale that makes the shorter source side exactly cover the square viewport at zoom 1. */
    fun baseScale(viewportPx: Float, srcWidth: Int, srcHeight: Int): Float =
        viewportPx / minOf(srcWidth, srcHeight).toFloat()

    /** Clamp zoom and keep the image covering the viewport without exposing empty edges. */
    fun clamp(transform: AvatarCropTransform, viewportPx: Float, srcWidth: Int, srcHeight: Int): AvatarCropTransform {
        val zoom = transform.zoom.coerceIn(AvatarCropTransform.MIN_ZOOM, AvatarCropTransform.MAX_ZOOM)
        if (viewportPx <= 0f || srcWidth <= 0 || srcHeight <= 0) {
            return AvatarCropTransform(zoom = zoom)
        }
        val scale = baseScale(viewportPx, srcWidth, srcHeight) * zoom
        val maxPanX = maxOf(0f, (srcWidth * scale - viewportPx) / 2f)
        val maxPanY = maxOf(0f, (srcHeight * scale - viewportPx) / 2f)
        return AvatarCropTransform(
            zoom = zoom,
            panX = transform.panX.coerceIn(-maxPanX, maxPanX),
            panY = transform.panY.coerceIn(-maxPanY, maxPanY),
        )
    }

    /** Source square that maps into the viewport for the current transform. */
    fun sourceRect(transform: AvatarCropTransform, viewportPx: Float, srcWidth: Int, srcHeight: Int): AvatarCropRect {
        val safeWidth = maxOf(1, srcWidth)
        val safeHeight = maxOf(1, srcHeight)
        val safeViewport = maxOf(1f, viewportPx)
        val clamped = clamp(transform, safeViewport, safeWidth, safeHeight)
        val scale = baseScale(safeViewport, safeWidth, safeHeight) * clamped.zoom
        val side = (safeViewport / scale).coerceAtMost(minOf(safeWidth, safeHeight).toFloat())
        val left = (safeWidth / 2f - (safeViewport / 2f + clamped.panX) / scale)
            .coerceIn(0f, safeWidth - side)
        val top = (safeHeight / 2f - (safeViewport / 2f + clamped.panY) / scale)
            .coerceIn(0f, safeHeight - side)
        return AvatarCropRect(left, top, side, side)
    }
}
