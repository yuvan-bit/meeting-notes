package com.meetingnotes.app.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AvatarCropMathTest {
    @Test fun `landscape source covers square viewport with centered square`() {
        val rect = AvatarCropMath.sourceRect(AvatarCropTransform(), viewportPx = 300f, srcWidth = 1000, srcHeight = 600)
        assertEquals(200f, rect.left, 0.01f)
        assertEquals(0f, rect.top, 0.01f)
        assertEquals(600f, rect.width, 0.01f)
        assertEquals(600f, rect.height, 0.01f)
    }

    @Test fun `portrait source covers square viewport with centered square`() {
        val rect = AvatarCropMath.sourceRect(AvatarCropTransform(), viewportPx = 300f, srcWidth = 600, srcHeight = 1000)
        assertEquals(0f, rect.left, 0.01f)
        assertEquals(200f, rect.top, 0.01f)
        assertEquals(600f, rect.width, 0.01f)
        assertEquals(600f, rect.height, 0.01f)
    }

    @Test fun `zoom is clamped to the supported range`() {
        assertEquals(4f, AvatarCropMath.clamp(AvatarCropTransform(zoom = 9f), 300f, 1000, 600).zoom, 0.001f)
        assertEquals(1f, AvatarCropMath.clamp(AvatarCropTransform(zoom = 0.1f), 300f, 1000, 600).zoom, 0.001f)
        assertEquals(2f, AvatarCropMath.clamp(AvatarCropTransform(zoom = 2f), 300f, 1000, 600).zoom, 0.001f)
    }

    @Test fun `pan is clamped so no empty edge is exposed`() {
        val limited = AvatarCropMath.clamp(
            AvatarCropTransform(zoom = 1f, panX = 9999f, panY = 9999f),
            300f, 1000, 600,
        )
        assertEquals(100f, limited.panX, 0.01f)
        assertEquals(0f, limited.panY, 0.01f)
    }

    @Test fun `panning at zoom one moves the crop window inside the source`() {
        val rect = AvatarCropMath.sourceRect(
            AvatarCropTransform(zoom = 1f, panX = -100f),
            300f, 1000, 600,
        )
        assertEquals(400f, rect.left, 0.01f)
        assertEquals(600f, rect.width, 0.01f)
        assertTrue(rect.left + rect.width <= 1000f + 0.01f)
    }

    @Test fun `zoom in shrinks the source square proportionally`() {
        val rect = AvatarCropMath.sourceRect(
            AvatarCropTransform(zoom = 2f),
            300f, 1000, 600,
        )
        assertEquals(300f, rect.width, 0.01f)
        assertEquals(300f, rect.height, 0.01f)
        assertEquals(350f, rect.left, 0.01f)
        assertEquals(150f, rect.top, 0.01f)
    }

    @Test fun `unmeasured viewport does not crash or move the crop`() {
        val clamped = AvatarCropMath.clamp(AvatarCropTransform(zoom = 2f, panX = 50f), 0f, 1000, 600)
        assertEquals(2f, clamped.zoom, 0.001f)
        assertEquals(0f, clamped.panX, 0.001f)
        val rect = AvatarCropMath.sourceRect(AvatarCropTransform(), 0f, 1000, 600)
        assertTrue(rect.width > 0f && rect.height > 0f)
    }
}
