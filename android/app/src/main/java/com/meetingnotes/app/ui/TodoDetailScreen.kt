package com.meetingnotes.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.CheckCircleOutline
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Replay
import androidx.compose.material.icons.filled.TaskAlt
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.meetingnotes.app.MeetingApp
import com.meetingnotes.app.data.TodoUpdateRequest
import com.meetingnotes.app.sync.TodoSyncScheduler
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

@Composable
fun TodoDetailScreen(
    todoId: String,
    onBack: () -> Unit,
    onEdit: (String) -> Unit,
) {
    val context = LocalContext.current
    val container = (context.applicationContext as MeetingApp).container
    val state by container.todoStore.state.collectAsState()
    val reminderKey = remember(todoId) { state.items.find { it.id == todoId }?.reminderKey }
    val todo = state.items.firstOrNull { it.id == todoId || it.reminderKey == (reminderKey ?: todoId) }
    var confirmDelete by remember { mutableStateOf(false) }
    val scheme = MaterialTheme.colorScheme

    Column(
        modifier = Modifier.fillMaxSize().background(scheme.background),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(start = 8.dp, end = 20.dp, top = 6.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回") }
            Column(verticalArrangement = Arrangement.spacedBy(1.dp)) {
                Text("任务记录", style = MaterialTheme.typography.labelSmall, color = scheme.primary)
                Text("待办详情", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
            }
        }
        if (todo == null) {
            Column(
                modifier = Modifier.fillMaxWidth().padding(24.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text("这条待办暂不可用", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
                Text("它可能已被删除，或仍在等待同步。", color = scheme.onSurfaceVariant)
                OutlinedButton(onClick = onBack) { Text("返回列表") }
            }
            return
        }

        Column(
            modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                color = if (todo.status == "suggested") scheme.tertiaryContainer else scheme.primaryContainer,
                shape = RoundedCornerShape(26.dp),
            ) {
                Column(modifier = Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Surface(color = scheme.surface.copy(alpha = 0.7f), shape = CircleShape) {
                            Text(
                                statusLabel(todo.status),
                                modifier = Modifier.padding(horizontal = 11.dp, vertical = 6.dp),
                                style = MaterialTheme.typography.labelMedium,
                                color = if (todo.status == "suggested") scheme.onTertiaryContainer else scheme.onPrimaryContainer,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                        if (todo.suggestedDone) {
                            Text("可能已完成", style = MaterialTheme.typography.labelMedium,
                                color = if (todo.status == "suggested") scheme.onTertiaryContainer else scheme.onPrimaryContainer)
                        }
                    }
                    Text(
                        todo.title,
                        style = MaterialTheme.typography.headlineSmall,
                        fontWeight = FontWeight.Bold,
                        color = if (todo.status == "suggested") scheme.onTertiaryContainer else scheme.onPrimaryContainer,
                    )
                    val deadline = buildList {
                        val absolute = runCatching {
                            Instant.parse(todo.dueAt).atZone(ZoneId.systemDefault())
                                .format(DateTimeFormatter.ofPattern("M月d日 HH:mm"))
                        }.getOrNull()
                        (absolute ?: todo.dueDate ?: todo.dueText).takeIf { it.isNotBlank() }?.let(::add)
                        if (todo.dueInferred) add("按消息时间推算")
                    }.joinToString(" · ")
                    if (deadline.isNotBlank()) {
                        Surface(color = scheme.surface.copy(alpha = 0.7f), shape = RoundedCornerShape(13.dp)) {
                            Text(
                                deadline,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp),
                                style = MaterialTheme.typography.labelLarge,
                                color = scheme.onSurface,
                            )
                        }
                    }
                }
            }

            if (todo.detail.isNotBlank()) {
                DetailSection(title = "说明") {
                    Text(todo.detail, style = MaterialTheme.typography.bodyLarge, color = scheme.onSurface)
                }
            }

            if (!todo.sourceTitle.isNullOrBlank() || todo.evidence.isNotBlank()) {
                DetailSection(title = "消息依据") {
                    if (!todo.sourceTitle.isNullOrBlank()) {
                        Text(todo.sourceTitle, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                    }
                    if (todo.evidence.isNotBlank()) {
                        Surface(color = scheme.surfaceVariant, shape = RoundedCornerShape(16.dp)) {
                            Text(
                                "“${todo.evidence}”",
                                modifier = Modifier.fillMaxWidth().padding(14.dp),
                                style = MaterialTheme.typography.bodyMedium,
                                color = scheme.onSurfaceVariant,
                            )
                        }
                    }
                    todo.latestCorrection?.let {
                        Text("最新更正", style = MaterialTheme.typography.labelMedium, color = scheme.primary)
                        Text(it, style = MaterialTheme.typography.bodyMedium)
                    }
                }
            }

            Surface(color = scheme.surface, shape = RoundedCornerShape(18.dp), tonalElevation = 1.dp) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Icon(Icons.Filled.TaskAlt, contentDescription = null, tint = scheme.tertiary, modifier = Modifier.size(20.dp))
                    Text(
                        "置信度 ${(minOf(todo.confidence, todo.ownerConfidence) * 100).toInt()}%" +
                            if (todo.forMe) " · 已判断为你的任务" else " · 请核对是否分配给你",
                        style = MaterialTheme.typography.bodySmall,
                        color = scheme.onSurfaceVariant,
                    )
                }
            }

            if (todo.status == "suggested") {
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Button(
                        modifier = Modifier.weight(1f),
                        onClick = {
                            container.todoStore.localUpdate(
                                todo.id,
                                TodoUpdateRequest(status = "open", forMe = true, assignee = "me", ownerConfidence = 1.0),
                            )
                            TodoSyncScheduler.enqueue(context)
                        },
                    ) { Text("我来做") }
                    OutlinedButton(
                        modifier = Modifier.weight(1f),
                        onClick = {
                            container.todoStore.localStatus(todo.id, "dismiss")
                            TodoSyncScheduler.enqueue(context)
                        },
                    ) { Text("与我无关") }
                }
            }

            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                when (todo.status) {
                    "done" -> OutlinedButton(
                        modifier = Modifier.weight(1f),
                        onClick = {
                            container.todoStore.localStatus(todo.id, "reopen")
                            TodoSyncScheduler.enqueue(context)
                        },
                    ) {
                        Icon(Icons.Filled.Replay, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.size(7.dp))
                        Text("重新打开")
                    }
                    "open" -> Button(
                        modifier = Modifier.weight(1f),
                        onClick = {
                            container.todoStore.localStatus(todo.id, "complete")
                            TodoSyncScheduler.enqueue(context)
                        },
                    ) {
                        Icon(Icons.Filled.CheckCircleOutline, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.size(7.dp))
                        Text("标记完成")
                    }
                }
                OutlinedButton(
                    modifier = Modifier.weight(1f),
                    onClick = { onEdit(todo.id) },
                ) {
                    Icon(Icons.Filled.Edit, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.size(7.dp))
                    Text("编辑")
                }
            }

            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                if (todo.status == "open") {
                    TextButton(onClick = {
                        container.todoStore.localStatus(todo.id, "dismiss")
                        TodoSyncScheduler.enqueue(context)
                    }) { Text("忽略") }
                }
                TextButton(onClick = { confirmDelete = true }) {
                    Icon(Icons.Filled.DeleteOutline, contentDescription = null, tint = scheme.error, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.size(5.dp))
                    Text("删除", color = scheme.error)
                }
            }
            Spacer(Modifier.size(4.dp))
        }
    }

    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("删除待办？") },
            text = { Text("删除后会同步到服务器，已完成记录也会一并隐藏。") },
            confirmButton = {
                TextButton(onClick = {
                    confirmDelete = false
                    todo?.let { container.todoStore.localStatus(it.id, "delete") }
                    TodoSyncScheduler.enqueue(context)
                    onBack()
                }) { Text("删除", color = scheme.error) }
            },
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("取消") } },
        )
    }
}

@Composable
private fun DetailSection(title: String, content: @Composable () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(9.dp)) {
        Text(title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(20.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        ) {
            Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                content()
            }
        }
    }
}

private fun statusLabel(status: String): String = when (status) {
    "suggested" -> "待确认"
    "open" -> "进行中"
    "done" -> "已完成"
    "dismissed" -> "已忽略"
    "cancelled" -> "已取消"
    else -> status
}
