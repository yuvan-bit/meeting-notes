package com.meetingnotes.app.ui

import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.meetingnotes.app.MeetingApp
import com.meetingnotes.app.capture.CaptureUploadScheduler
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
fun CaptureDiagnosticsScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val container = (context.applicationContext as MeetingApp).container
    val buffer by container.captureBuffer.state.collectAsState()
    val sources by container.chatSources.items.collectAsState()
    val scope = rememberCoroutineScope()
    val recent = buffer.items.sortedByDescending { it.capturedAt }.take(50)
    var confirmClear by remember { mutableStateOf(false) }
    var clearNotice by remember { mutableStateOf<String?>(null) }

    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        LazyColumn(
            modifier = Modifier.widthIn(max = 840.dp).fillMaxSize(),
            contentPadding = androidx.compose.foundation.layout.PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onBack) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
                }
                Column {
                    Text("采集诊断", style = MaterialTheme.typography.titleLarge)
                    Text(
                        "最近 50 条待上传消息 · 缓存有效期 24 小时",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
        item { CaptureHealthCard() }
        item {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = {
                    context.startActivity(
                        Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    )
                }, modifier = Modifier.fillMaxWidth()) { Text("通知使用权") }
                OutlinedButton(onClick = {
                    context.startActivity(
                        Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    )
                }, modifier = Modifier.fillMaxWidth()) { Text("电池优化") }
                OutlinedButton(onClick = {
                    context.startActivity(
                        Intent(
                            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                            Uri.parse("package:${context.packageName}"),
                        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    )
                }, modifier = Modifier.fillMaxWidth()) { Text("应用设置") }
            }
        }
        item {
            Card(
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.surface
                )
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        "白名单 ${sources.count { it.enabled }}/${sources.size} 个 · " +
                            "待上传 ${buffer.items.size} 条 · 隐藏详情 ${buffer.hiddenContent} 次",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        "成功入库 "+buffer.accepted+" 条 · 重放过滤 "+buffer.replayed+" 条\n" +
                            "会话未匹配 "+buffer.unmatched+" 次 · 无正文或摘要 "+buffer.empty+" 次\n" +
                            "过期 "+buffer.expired+" 条 · 超出容量 "+buffer.overflow+" 条 · 处理失败 "+buffer.failures+" 次",
                        style = MaterialTheme.typography.bodySmall,
                        color = if (buffer.failures > 0 || buffer.overflow > 0) MaterialTheme.colorScheme.error
                            else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    val uploadError = container.settings.lastChatUploadError
                    if (buffer.localPending.isNotEmpty()) {
                        OutlinedButton(onClick = { scope.launch(kotlinx.coroutines.Dispatchers.IO) {
                            com.meetingnotes.app.capture.LocalCheckWorker.checkNow(context)
                        } }) { Text("重试本机识别（无需联网）") }
                    }
                    if (uploadError.isNotBlank()) {
                        Text(
                            "上次上传失败：$uploadError",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = { CaptureUploadScheduler.enqueue(context) }) {
                            Text("立即上传")
                        }
                        TextButton(onClick = { confirmClear = true }) {
                            Text("清空本地缓冲", color = MaterialTheme.colorScheme.error)
                        }
                    }
                    clearNotice?.let {
                        Text(
                            it,
                            style = MaterialTheme.typography.bodySmall,
                            color = if (it.startsWith("清除失败")) MaterialTheme.colorScheme.error
                                else MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
        if (recent.isEmpty()) {
            item {
                Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)) {
                    Text(
                        "当前无待上传消息。已上传的消息不在本机缓冲区保留正文。",
                        modifier = Modifier.fillMaxWidth().padding(16.dp),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
        items(recent, key = { it.clientMsgId }) { message ->
            val existing = sources.any {
                it.app == message.app && it.title == message.title
            }
            Card(
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.surface
                )
            ) {
                Column(
                    modifier = Modifier.padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(
                        "${message.title} · ${if (message.app == "wechat") "微信" else "企业微信"}",
                        style = MaterialTheme.typography.titleSmall,
                    )
                    Text(
                        message.text,
                        style = MaterialTheme.typography.bodySmall,
                        maxLines = 4,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        buildString {
                            append(message.capturedAt)
                            append(" · ")
                            append(message.fidelity)
                            if (message.possiblyTruncated) append(" · 可能截断")
                            if (!message.sender.isNullOrBlank()) append(" · ${message.sender}")
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (!existing) {
                        TextButton(onClick = {
                            container.chatSources.addLocal(message.app, message.title)
                            scope.launch {
                                runCatching {
                                    container.chatSources.addRemote(
                                        container.api,
                                        message.app,
                                        message.title,
                                    )
                                }
                            }
                        }) { Text("加入白名单") }
                    }
                }
            }
        }
        }
    }

    if (confirmClear) {
        AlertDialog(
            onDismissRequest = { confirmClear = false },
            title = { Text("清空本机聊天缓冲？") },
            text = { Text("尚未上传的消息正文会从这台手机移除，之后无法由本机补传。") },
            confirmButton = {
                TextButton(onClick = {
                    confirmClear = false
                    scope.launch {
                        val cleared = withContext(Dispatchers.IO) { container.captureBuffer.clear() }
                        clearNotice = if (cleared) "本机聊天缓冲已清除。" else "清除失败；消息可能仍保留，请重试。"
                    }
                }) { Text("清空缓冲", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { confirmClear = false }) { Text("保留消息") } },
        )
    }
}
