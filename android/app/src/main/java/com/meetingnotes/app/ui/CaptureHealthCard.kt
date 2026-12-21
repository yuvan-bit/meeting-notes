package com.meetingnotes.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.meetingnotes.app.MeetingApp
import com.meetingnotes.app.capture.ChatHealthReporter
import com.meetingnotes.app.data.chat.DeviceHealthEntry

@Composable
fun CaptureHealthCard() {
    val context = LocalContext.current
    val container = (context.applicationContext as MeetingApp).container
    var loading by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var entries by remember { mutableStateOf<List<DeviceHealthEntry>>(emptyList()) }
    var reload by remember { mutableIntStateOf(0) }

    LaunchedEffect(reload) {
        if (!container.settings.isPaired) return@LaunchedEffect
        loading = true
        error = null
        try {
            entries = container.api.deviceHealth().items
        } catch (e: Exception) {
            error = e.message ?: "无法读取设备状态"
        } finally {
            loading = false
        }
    }

    val self = entries.firstOrNull { it.deviceId == container.settings.deviceId }
    val capture = entries.firstOrNull {
        it.role == "phone" && it.kind == "capture" && it.deviceId != container.settings.deviceId
    }
    val notificationAccess = ChatHealthReporter.isNotificationAccessEnabled(context)
    val buffer by container.captureBuffer.state.collectAsState()
    val connected by com.meetingnotes.app.capture.ChatNotificationListener.connected.collectAsState()

    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("采集状态", style = MaterialTheme.typography.titleMedium)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (loading) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            strokeWidth = 2.dp,
                        )
                    }
                    IconButton(onClick = { reload += 1 }, enabled = !loading) {
                        Icon(Icons.Filled.Refresh, contentDescription = "刷新")
                    }
                }
            }
            StatusRow(
                ok = notificationAccess,
                text = if (notificationAccess) "通知使用权已开启" else "通知使用权未开启",
            )
            if (notificationAccess) {
                StatusRow(connected, if (connected) "系统通知监听已连接" else "监听尚未连接，期间可能漏收",
                    warning = !connected)
            }
            if (self?.health?.batteryOptimized == true) {
                StatusRow(false, "系统可能限制后台运行", warning = true)
            }
            StatusRow(
                ok = buffer.items.isEmpty(),
                text = if (buffer.items.isEmpty()) {
                    "本机暂无待上传消息"
                } else {
                    "本机待上传 ${buffer.items.size} 条"
                },
                warning = buffer.items.isNotEmpty(),
            )
            if (buffer.hiddenContent > 0) {
                Text(
                    "隐藏详情或原图不可读：${buffer.hiddenContent} 次，可分享文字/图片到「补录聊天」，或在待办页导入原图。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (container.settings.deviceKind != "capture") {
                val waiting = buffer.localPending.size
                StatusRow(waiting == 0, if (waiting == 0) "本机已检查 "+buffer.localChecked+" 条，暂无待识别消息"
                    else "本机还有 "+waiting+" 条待识别，可在采集诊断中重试", warning = waiting > 0)
                Text("手机本地识别和提醒无需电脑在线。联网后同步到配对服务器。",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (capture != null) {
                val minutes = (capture.ageSeconds ?: 0) / 60
                StatusRow(
                    ok = capture.online,
                    text = if (capture.online) {
                        "采集节点 ${capture.name} 在线"
                    } else {
                        "采集节点 ${capture.name} 已离线 ${minutes} 分钟"
                    },
                    warning = !capture.online,
                )
            }
            error?.let {
                Surface(
                    color = MaterialTheme.colorScheme.errorContainer,
                    shape = MaterialTheme.shapes.medium,
                ) {
                    Text(
                        it,
                        modifier = Modifier.fillMaxWidth().padding(12.dp),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onErrorContainer,
                    )
                }
            }
        }
    }
}

@Composable
private fun StatusRow(ok: Boolean, text: String, warning: Boolean = false) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Icon(
            if (ok) Icons.Filled.CheckCircle else Icons.Filled.ErrorOutline,
            contentDescription = null,
            tint = when {
                ok -> MaterialTheme.colorScheme.primary
                warning -> MaterialTheme.colorScheme.tertiary
                else -> MaterialTheme.colorScheme.error
            },
            modifier = Modifier.size(16.dp),
        )
        Text(
            text,
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.padding(start = 8.dp),
        )
    }
}
