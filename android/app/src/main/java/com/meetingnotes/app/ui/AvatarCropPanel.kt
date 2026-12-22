package com.meetingnotes.app.ui

import android.graphics.Bitmap
import android.graphics.Paint
import android.graphics.RectF
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

/**
 * Interactive avatar cropper: drag with one finger, pinch (or use the slider) to zoom,
 * then confirm to turn the square around the circle guide into a 512px square avatar.
 */
@Composable
internal fun AvatarCropPanel(
    bitmap: Bitmap,
    busy: Boolean,
    error: String?,
    onCancel: () -> Unit,
    onConfirm: (AvatarCropRect) -> Unit,
) {
    var transform by remember(bitmap) { mutableStateOf(AvatarCropTransform()) }
    var viewportPx by remember(bitmap) { mutableFloatStateOf(0f) }
    val clamped = AvatarCropMath.clamp(transform, viewportPx, bitmap.width, bitmap.height)
    val sourceRect = remember(clamped, viewportPx, bitmap.width, bitmap.height) {
        if (viewportPx > 0f) AvatarCropMath.sourceRect(clamped, viewportPx, bitmap.width, bitmap.height) else null
    }
    Column(
        Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)
            .padding(horizontal = 20.dp, vertical = 8.dp),
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onCancel, enabled = !busy) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "取消裁切")
            }
            Column(Modifier.weight(1f)) {
                Text(
                    "账号资料",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary,
                )
                Text(
                    "裁切头像",
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.SemiBold,
                )
            }
        }
        Text(
            "拖动图片或用双指缩放，把想保留的部分放进圆圈；确认后保存为方形头像。",
            modifier = Modifier.padding(top = 4.dp, bottom = 10.dp),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (error != null) {
            Surface(
                color = MaterialTheme.colorScheme.errorContainer,
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
            ) {
                Text(
                    error,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                    color = MaterialTheme.colorScheme.onErrorContainer,
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }
        BoxWithConstraints(
            modifier = Modifier.fillMaxWidth().weight(1f),
            contentAlignment = Alignment.Center,
        ) {
            val side = minOf(maxWidth * 0.9f, maxHeight).coerceAtMost(360.dp)
            Box(
                modifier = Modifier
                    .size(side)
                    .clip(RoundedCornerShape(24.dp))
                    .background(Color.Black)
                    .semantics { contentDescription = "头像裁切预览，可拖动和双指缩放" }
                    .onSizeChanged { viewportPx = it.width.toFloat() }
                    .pointerInput(bitmap, busy) {
                        detectTransformGestures { _, pan, zoom, _ ->
                            if (!busy) {
                                transform = AvatarCropMath.clamp(
                                    transform.copy(
                                        zoom = transform.zoom * zoom,
                                        panX = transform.panX + pan.x,
                                        panY = transform.panY + pan.y,
                                    ),
                                    viewportPx,
                                    bitmap.width,
                                    bitmap.height,
                                )
                            }
                        }
                    },
            ) {
                Canvas(Modifier.fillMaxSize()) {
                    val rect = sourceRect ?: return@Canvas
                    val paint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG or Paint.DITHER_FLAG)
                    val srcLeft = rect.left.toInt().coerceIn(0, maxOf(0, bitmap.width - 1))
                    val srcTop = rect.top.toInt().coerceIn(0, maxOf(0, bitmap.height - 1))
                    val srcRight = (rect.left + rect.width).toInt().coerceIn(srcLeft + 1, bitmap.width)
                    val srcBottom = (rect.top + rect.height).toInt().coerceIn(srcTop + 1, bitmap.height)
                    drawIntoCanvas { canvas ->
                        canvas.nativeCanvas.drawBitmap(
                            bitmap,
                            android.graphics.Rect(srcLeft, srcTop, srcRight, srcBottom),
                            RectF(0f, 0f, size.width, size.height),
                            paint,
                        )
                    }
                    val center = Offset(size.width / 2f, size.height / 2f)
                    val radius = size.minDimension / 2f
                    val outsideCircle = Path().apply {
                        fillType = PathFillType.EvenOdd
                        addRect(Rect(0f, 0f, size.width, size.height))
                        addOval(Rect(center.x - radius + 1.5f, center.y - radius + 1.5f, center.x + radius - 1.5f, center.y + radius - 1.5f))
                    }
                    drawPath(outsideCircle, Color.Black.copy(alpha = 0.55f))
                    drawCircle(
                        color = Color.White.copy(alpha = 0.95f),
                        radius = radius - 1.5f,
                        center = center,
                        style = Stroke(width = 2.dp.toPx()),
                    )
                }
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("缩放", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Slider(
                value = transform.zoom,
                onValueChange = { value ->
                    if (!busy) {
                        transform = AvatarCropMath.clamp(
                            transform.copy(zoom = value),
                            viewportPx,
                            bitmap.width,
                            bitmap.height,
                        )
                    }
                },
                valueRange = AvatarCropTransform.MIN_ZOOM..AvatarCropTransform.MAX_ZOOM,
                enabled = !busy,
                modifier = Modifier.weight(1f).padding(horizontal = 8.dp),
            )
            TextButton(
                onClick = { transform = AvatarCropTransform() },
                enabled = !busy,
                modifier = Modifier.heightIn(min = 48.dp),
            ) { Text("重置") }
        }
        Row(
            modifier = Modifier.fillMaxWidth().padding(top = 4.dp, bottom = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            OutlinedButton(
                onClick = onCancel,
                enabled = !busy,
                modifier = Modifier.weight(1f).heightIn(min = 52.dp),
            ) { Text("取消") }
            Button(
                onClick = { sourceRect?.let(onConfirm) },
                enabled = !busy && sourceRect != null,
                modifier = Modifier.weight(1f).heightIn(min = 52.dp),
            ) {
                if (busy) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(18.dp),
                        strokeWidth = 2.dp,
                        color = MaterialTheme.colorScheme.onPrimary,
                    )
                } else {
                    Text("使用这张图片")
                }
            }
        }
    }
}
