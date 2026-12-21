package com.meetingnotes.app.course

import android.content.Intent
import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.FileProvider
import java.io.File
import java.time.LocalDate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Generates a shareable weekly timetable image and lets the user share or save it. */
@Composable
internal fun TimetableExportDialog(
    request: TimetableExportRequest,
    today: LocalDate,
    onClose: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var bitmap by remember(request) { mutableStateOf<Bitmap?>(null) }
    var cacheFile by remember(request) { mutableStateOf<File?>(null) }
    var loading by remember(request) { mutableStateOf(true) }
    var busy by remember(request) { mutableStateOf(false) }
    var error by remember(request) { mutableStateOf<String?>(null) }
    var notice by remember(request) { mutableStateOf<String?>(null) }
    val cacheName = remember(request) { "lingxu-week-${request.week}-${request.term.monday}.png" }
    val galleryName = remember(request) { "课表-第${request.week}周-${request.term.monday}.png" }

    LaunchedEffect(request) {
        loading = true
        error = null
        val generated = withContext(Dispatchers.Default) {
            runCatching { renderWeekTimetable(request, today) }
        }
        generated.onSuccess { rendered ->
            bitmap = rendered
            runCatching {
                withContext(Dispatchers.IO) {
                    writeTimetableCachePng(context.applicationContext, rendered, cacheName)
                }
            }.onSuccess { cacheFile = it }
        }.onFailure { error = it.message ?: "生成课表图片失败" }
        loading = false
    }

    fun share() {
        val rendered = bitmap ?: return
        scope.launch {
            busy = true
            error = null
            try {
                val file = cacheFile ?: withContext(Dispatchers.IO) {
                    writeTimetableCachePng(context.applicationContext, rendered, cacheName)
                }.also { cacheFile = it }
                val uri = FileProvider.getUriForFile(context, "${context.packageName}.files", file)
                val intent = Intent(Intent.ACTION_SEND).apply {
                    type = "image/png"
                    putExtra(Intent.EXTRA_STREAM, uri)
                    putExtra(Intent.EXTRA_TEXT, "第 ${request.week} 周课表 · ${request.title}")
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                context.startActivity(
                    Intent.createChooser(intent, "分享第 ${request.week} 周课表")
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            } catch (e: Exception) {
                error = e.message ?: "无法分享课表图片"
            } finally {
                busy = false
            }
        }
    }

    fun save() {
        val rendered = bitmap ?: return
        scope.launch {
            busy = true
            error = null
            notice = null
            runCatching {
                withContext(Dispatchers.IO) {
                    saveTimetableToGallery(context.applicationContext, rendered, galleryName)
                }
            }.onSuccess { notice = it }
                .onFailure { error = it.message ?: "保存课表图片失败" }
            busy = false
        }
    }

    AlertDialog(
        onDismissRequest = { if (!busy) onClose() },
        properties = DialogProperties(
            dismissOnBackPress = !busy,
            dismissOnClickOutside = !busy,
        ),
        title = { Text("第 ${request.week} 周课表") },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                when {
                    loading -> {
                        CircularProgressIndicator(Modifier.size(32.dp), strokeWidth = 3.dp)
                        Text(
                            "正在生成课表图片…",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    bitmap != null -> {
                        Image(
                            bitmap = bitmap!!.asImageBitmap(),
                            contentDescription = "第 ${request.week} 周课表预览",
                            modifier = Modifier.fillMaxWidth().heightIn(max = 380.dp).clip(RoundedCornerShape(14.dp)),
                            contentScale = ContentScale.Fit,
                        )
                        Text(
                            "${bitmap!!.width} × ${bitmap!!.height} PNG · 可保存到相册或直接分享",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center,
                        )
                    }
                    else -> Text(
                        error ?: "生成课表图片失败",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
                if (bitmap != null) {
                    error?.let { message ->
                        Surface(
                            shape = RoundedCornerShape(14.dp),
                            color = MaterialTheme.colorScheme.errorContainer,
                        ) {
                            Text(
                                message,
                                modifier = Modifier.fillMaxWidth().padding(10.dp),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onErrorContainer,
                            )
                        }
                    }
                    notice?.let { message ->
                        Surface(
                            shape = RoundedCornerShape(14.dp),
                            color = MaterialTheme.colorScheme.primaryContainer,
                        ) {
                            Text(
                                message,
                                modifier = Modifier.fillMaxWidth().padding(10.dp),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onPrimaryContainer,
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(enabled = bitmap != null && !busy, onClick = { share() }) {
                Icon(Icons.Filled.Share, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text("分享")
            }
        },
        dismissButton = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                TextButton(enabled = bitmap != null && !busy, onClick = { save() }) {
                    Icon(Icons.Filled.Download, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(if (busy) "保存中…" else "保存图片")
                }
                TextButton(enabled = !busy, onClick = onClose) { Text("关闭") }
            }
        },
    )
}
