package com.meetingnotes.app.ui

import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.meetingnotes.app.MeetingApp
import com.meetingnotes.app.capture.CaptureUploadScheduler
import kotlinx.coroutines.launch

@Composable
fun CaptureDiagnosticsScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val container = (context.applicationContext as MeetingApp).container
    val buffer by container.captureBuffer.state.collectAsState()
    val sources by container.chatSources.items.collectAsState()
    val scope = rememberCoroutineScope()
    val recent = buffer.items.sortedByDescending { it.capturedAt }.take(50)

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = androidx.compose.foundation.layout.PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onBack) {
                    Icon(Icons.Filled.ArrowBack, contentDescription = "返回")
                }
                Column {
                    Text("采集诊断", style = MaterialTheme.typography.titleLarge)
                    Text(
                        "最近 50 条本地捕获；原文 24 小时后自动清除",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
        item { CaptureHealthCard() }
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = {
                    context.startActivity(
                        Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    )
                }) { Text("通知使用权") }
                OutlinedButton(onClick = {
                    context.startActivity(
                        Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    )
                }) { Text("电池优化") }
                OutlinedButton(onClick = {
                    context.startActivity(
                        Intent(
                            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                            Uri.parse("package:${context.packageName}"),
                        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    )
                }) { Text("应用设置") }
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
                    val uploadError = container.settings.lastChatUploadError
                    if (uploadError.isNotBlank()) {
                        Text(
                            "上次上传失败：$uploadError",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = { CaptureUploadScheduler.enqueue(context) }) {
                            Text("立即上传")
                        }
                        TextButton(onClick = { container.captureBuffer.clear() }) {
                            Text("清空本地缓冲", color = MaterialTheme.colorScheme.error)
                        }
                    }
                }
            }
        }
        if (recent.isEmpty()) {
            item {
                Text(
                    "还没有捕获记录。确认通知使用权已开启，并在微信/企微收到一条白名单会话的新消息。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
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
