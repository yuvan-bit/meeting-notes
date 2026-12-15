package com.meetingnotes.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.meetingnotes.app.MeetingApp
import com.meetingnotes.app.sync.TodoSyncScheduler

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

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row {
            IconButton(onClick = onBack) {
                Icon(Icons.Filled.ArrowBack, contentDescription = "返回")
            }
            Text(
                "待办详情",
                style = MaterialTheme.typography.titleLarge,
                modifier = Modifier.padding(top = 10.dp),
            )
        }
        if (todo == null) {
            Text(
                "这条待办已被删除或尚未同步。",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            return@Column
        }
        Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    todo.title,
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.Bold,
                )
                if (todo.detail.isNotBlank()) {
                    Text(todo.detail, style = MaterialTheme.typography.bodyMedium)
                }
                Text(
                    buildList {
                        val absolute = runCatching { java.time.Instant.parse(todo.dueAt).atZone(java.time.ZoneId.systemDefault())
                            .format(java.time.format.DateTimeFormatter.ofPattern("M月d日 HH:mm")) }.getOrNull()
                        (absolute ?: todo.dueDate ?: todo.dueText).takeIf { it.isNotBlank() }?.let { add(it) }
                        if (todo.dueInferred) add("按消息时间推算")
                    }.joinToString(" · "),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (!todo.sourceTitle.isNullOrBlank()) {
                    Text(
                        "来源：${todo.sourceTitle}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Text(
                    "状态：${statusLabel(todo.status)}" +
                        if (todo.suggestedDone) " · 聊天中提示可能已完成" else "",
                    style = MaterialTheme.typography.bodySmall,
                    color = if (todo.suggestedDone) MaterialTheme.colorScheme.tertiary
                    else MaterialTheme.colorScheme.onSurfaceVariant,
                )
                todo.latestCorrection?.let { Text("最新更正 · $it", color = MaterialTheme.colorScheme.primary) }
                if (todo.evidence.isNotBlank()) {
                    Card(
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.surfaceVariant
                        )
                    ) {
                        Text(
                            "“${todo.evidence}”",
                            modifier = Modifier.padding(12.dp),
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                }
                Text(
                    "置信度：${(minOf(todo.confidence, todo.ownerConfidence) * 100).toInt()}%" +
                        if (todo.forMe) "" else " · 可能不是给我的",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        if (todo.status == "suggested") {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = {
                    container.todoStore.localUpdate(todo.id, com.meetingnotes.app.data.TodoUpdateRequest(
                        status = "open", forMe = true, assignee = "me", ownerConfidence = 1.0))
                    TodoSyncScheduler.enqueue(context)
                }) { Text("我来做") }
                OutlinedButton(onClick = {
                    container.todoStore.localStatus(todo.id, "dismiss")
                    TodoSyncScheduler.enqueue(context)
                }) { Text("与我无关") }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (todo.status == "done") {
                OutlinedButton(onClick = {
                    container.todoStore.localStatus(todo.id, "reopen")
                    TodoSyncScheduler.enqueue(context)
                }) { Text("重新打开") }
            } else if (todo.status == "open") {
                Button(onClick = {
                    container.todoStore.localStatus(todo.id, "complete")
                    TodoSyncScheduler.enqueue(context)
                }) { Text("完成") }
            }
            OutlinedButton(onClick = { onEdit(todo.id) }) { Text("编辑") }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (todo.status == "open") OutlinedButton(onClick = {
                container.todoStore.localStatus(todo.id, "dismiss")
                TodoSyncScheduler.enqueue(context)
            }) { Text("忽略") }
            TextButton(onClick = { confirmDelete = true }) {
                Text("删除", color = MaterialTheme.colorScheme.error)
            }
        }
    }

    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("删除待办？") },
            text = { Text("删除后会同步到服务器；已完成记录也一并隐藏。") },
            confirmButton = {
                TextButton(onClick = {
                    confirmDelete = false
                    todo?.let { container.todoStore.localStatus(it.id, "delete") }
                    TodoSyncScheduler.enqueue(context)
                    onBack()
                }) { Text("删除", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { confirmDelete = false }) { Text("取消") }
            },
        )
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
