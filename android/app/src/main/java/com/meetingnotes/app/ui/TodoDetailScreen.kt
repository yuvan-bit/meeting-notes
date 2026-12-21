package com.meetingnotes.app.ui

import com.meetingnotes.app.ui.theme.AdaptiveShape
import com.meetingnotes.app.ui.theme.LocalCutawayUi
import com.meetingnotes.app.ui.cutaway.CutawayCaption
import com.meetingnotes.app.ui.cutaway.CutawayRule
import com.meetingnotes.app.ui.cutaway.CutawaySpectrum

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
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
import com.meetingnotes.app.personal.ProminencePlan
import com.meetingnotes.app.personal.Reminders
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
    val storageIssue by container.todoStore.storageIssue.collectAsState()
    val reminderKey = remember(todoId) { state.items.find { it.id == todoId }?.reminderKey }
    val todo = state.items.firstOrNull { it.id == todoId || it.reminderKey == (reminderKey ?: todoId) }
    val cutaway = LocalCutawayUi.current
    var confirmDelete by remember { mutableStateOf(false) }
    val scheme = MaterialTheme.colorScheme

    fun persist(action: () -> Unit): Boolean = try {
        action()
        true
    } catch (failure: java.io.IOException) {
        if (container.todoStore.storageIssue.value == null) throw failure
        false
    }

    Column(
        modifier = Modifier.fillMaxSize().background(scheme.background),
    ) {
        Row(
            modifier = Modifier
                .widthIn(max = 720.dp)
                .fillMaxWidth()
                .align(Alignment.CenterHorizontally)
                .padding(start = 8.dp, end = 20.dp, top = 6.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回") }
            if (cutaway) {
                CutawayCaption("PLATE 03 / TASK", Modifier.weight(1f), scheme.primary)
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(1.dp)) {
                    Text("任务记录", style = MaterialTheme.typography.labelSmall, color = scheme.primary)
                    Text(
                        todo?.title ?: "待办详情",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
        if (storageIssue != null || todo == null) {
            Column(
                modifier = Modifier.widthIn(max = 720.dp).fillMaxWidth().align(Alignment.CenterHorizontally).padding(24.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                if (cutaway) CutawayCaption("SPECIMEN / UNAVAILABLE", color = scheme.error)
                Text(if (cutaway) "未检出此条记录" else "这条待办暂不可用",
                    style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
                Text(storageIssue ?: "它可能已被删除，或仍在等待同步。", color = scheme.onSurfaceVariant)
                OutlinedButton(onClick = onBack) { Text("返回列表") }
            }
            return
        }

        Column(
            modifier = Modifier
                .widthIn(max = 720.dp)
                .fillMaxWidth()
                .fillMaxHeight()
                .align(Alignment.CenterHorizontally)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            if (cutaway) {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(top = 12.dp, bottom = 17.dp),
                    verticalArrangement = Arrangement.spacedBy(11.dp),
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        CutawayCaption("FIG. 03  /  ${statusLabel(todo.status)}", color = scheme.onSurfaceVariant)
                        if (todo.suggestedDone) {
                            CutawayCaption(" · 可能已完成", color = scheme.tertiary)
                        }
                    }
                    Text(
                        todo.title,
                        style = MaterialTheme.typography.headlineLarge,
                        fontWeight = FontWeight.Bold,
                        color = scheme.onBackground,
                    )
                    CutawaySpectrum(Modifier.padding(top = 2.dp, bottom = 2.dp))
                    val deadline = buildList {
                        val absolute = runCatching {
                            Instant.parse(todo.dueAt).atZone(ZoneId.systemDefault())
                                .format(DateTimeFormatter.ofPattern("M月d日 HH:mm"))
                        }.getOrNull()
                        (absolute ?: todo.dueDate ?: todo.dueText).takeIf { it.isNotBlank() }?.let(::add)
                        if (absolute == null && todo.dueDate != null) {
                            todo.dueTimezone?.takeIf { it != ZoneId.systemDefault().id }?.let(::add)
                        }
                        if (todo.dueInferred) add("按消息时间推算")
                    }.joinToString(" · ")
                    if (deadline.isNotBlank()) {
                        CutawayCaption("DUE  /  $deadline", color = if (todo.dueInferred) scheme.tertiary else scheme.onSurfaceVariant)
                    }
                }
            } else {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    color = if (todo.status == "suggested") scheme.tertiaryContainer else scheme.primaryContainer,
                    shape = AdaptiveShape(RoundedCornerShape(26.dp)),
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
                            if (absolute == null && todo.dueDate != null) {
                                todo.dueTimezone?.takeIf { it != ZoneId.systemDefault().id }?.let(::add)
                            }
                            if (todo.dueInferred) add("按消息时间推算")
                        }.joinToString(" · ")
                        if (deadline.isNotBlank()) {
                            Surface(color = scheme.surface.copy(alpha = 0.7f), shape = AdaptiveShape(RoundedCornerShape(13.dp))) {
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
            }

            if (todo.detail.isNotBlank()) {
                DetailSection(title = if (cutaway) "01 / 说明" else "说明", cutaway = cutaway) {
                    Text(todo.detail, style = MaterialTheme.typography.bodyLarge, color = scheme.onSurface)
                }
            }

            if (!todo.sourceTitle.isNullOrBlank() || todo.evidence.isNotBlank()) {
                DetailSection(title = if (cutaway) "02 / 消息依据" else "消息依据", cutaway = cutaway) {
                    if (!todo.sourceTitle.isNullOrBlank()) {
                        Text(todo.sourceTitle, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                    }
                    if (todo.evidence.isNotBlank()) {
                        if (cutaway) {
                            Column {
                                CutawayRule()
                                Text(
                                    "“${todo.evidence}”",
                                    modifier = Modifier.fillMaxWidth().padding(vertical = 12.dp),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = scheme.onSurfaceVariant,
                                )
                            }
                        } else Surface(color = scheme.surfaceVariant, shape = AdaptiveShape(RoundedCornerShape(16.dp))) {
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

            if (cutaway) {
                Column(Modifier.fillMaxWidth().padding(vertical = 5.dp)) {
                    CutawayRule()
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(vertical = 13.dp),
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
                    CutawayRule()
                }
            } else Surface(color = scheme.surface, shape = AdaptiveShape(RoundedCornerShape(18.dp)), tonalElevation = 1.dp) {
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

            if (ProminencePlan.active(todo)) {
                DetailSection(title = if (cutaway) "03 / 持续醒目" else "持续醒目", cutaway = cutaway) {
                    Text(if (todo.dueAt == null && todo.dueDate == null)
                        "首次识别后突出显示 24 小时。取消醒目会保留这条待办。"
                        else "突出显示至截止时间。取消醒目会保留这条待办。")
                    TextButton(onClick = {
                        persist {
                            container.todoStore.cancelProminence(todo.id)
                            Reminders.reconcile(context)
                            TodoSyncScheduler.enqueue(context)
                        }
                    }) { Text("取消醒目") }
                }
            }

            if (todo.status == "suggested") {
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Button(
                        modifier = Modifier.weight(1f),
                        onClick = {
                            persist {
                                container.todoStore.localUpdate(
                                    todo.id,
                                    TodoUpdateRequest(status = "open", forMe = true, assignee = "me", ownerConfidence = 1.0),
                                )
                                TodoSyncScheduler.enqueue(context)
                            }
                        },
                    ) { Text("我来做") }
                    OutlinedButton(
                        modifier = Modifier.weight(1f),
                        onClick = {
                            persist {
                                container.todoStore.localStatus(todo.id, "dismiss")
                                TodoSyncScheduler.enqueue(context)
                            }
                        },
                    ) { Text("与我无关") }
                }
            }

            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                when (todo.status) {
                    "done" -> OutlinedButton(
                        modifier = Modifier.weight(1f),
                        onClick = {
                            persist {
                                container.todoStore.localStatus(todo.id, "reopen")
                                TodoSyncScheduler.enqueue(context)
                            }
                        },
                    ) {
                        Icon(Icons.Filled.Replay, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.size(7.dp))
                        Text("重新打开")
                    }
                    "open" -> Button(
                        modifier = Modifier.weight(1f),
                        onClick = {
                            persist {
                                container.todoStore.localStatus(todo.id, "complete")
                                TodoSyncScheduler.enqueue(context)
                            }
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
                        persist {
                            container.todoStore.localStatus(todo.id, "dismiss")
                            TodoSyncScheduler.enqueue(context)
                        }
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
                    if (persist {
                        todo?.let { container.todoStore.localStatus(it.id, "delete") }
                        TodoSyncScheduler.enqueue(context)
                    }) onBack()
                }) { Text("删除", color = scheme.error) }
            },
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("取消") } },
        )
    }
}

@Composable
private fun DetailSection(title: String, cutaway: Boolean = false, content: @Composable () -> Unit) {
    if (cutaway) {
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(9.dp)) {
            CutawayRule()
            CutawayCaption(title, Modifier.padding(top = 9.dp))
            content()
            CutawayRule()
        }
        return
    }
    Column(verticalArrangement = Arrangement.spacedBy(9.dp)) {
        Text(title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = AdaptiveShape(RoundedCornerShape(20.dp)),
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
