package com.meetingnotes.app.ui

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.meetingnotes.app.MeetingApp
import com.meetingnotes.app.data.TodoGroup
import com.meetingnotes.app.data.TodoGrouping
import com.meetingnotes.app.data.TodoItem
import com.meetingnotes.app.personal.ReminderPlan
import com.meetingnotes.app.personal.Reminders
import com.meetingnotes.app.sync.TodoSyncScheduler
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter

@Composable
fun TodoScreen(
    onOpenTodo: (String) -> Unit,
    onCreate: () -> Unit,
) {
    val context = LocalContext.current
    val container = (context.applicationContext as MeetingApp).container
    val state by container.todoStore.state.collectAsState()
    val scope = rememberCoroutineScope()
    var tick by remember { mutableIntStateOf(0) }
    var onlyMine by remember { mutableStateOf(true) }
    var completing by remember { mutableStateOf<TodoItem?>(null) }
    var busy by remember { mutableStateOf(false) }
    val mainPhone = container.settings.deviceKind != "capture"
    val focused = LocalWindowInfo.current.isWindowFocused
    val notifications = remember(tick, focused) { mainPhone && Reminders.enabled(context) }
    val exact = remember(tick, focused) { mainPhone && Reminders.exact(context) }

    LaunchedEffect(Unit) {
        TodoSyncScheduler.enqueue(context)
        while (true) {
            delay(60_000)
            tick += 1
        }
    }

    val now = remember(tick, focused, state.items) { ZonedDateTime.now() }
    val next = remember(state.items, now, mainPhone) {
        if (mainPhone) ReminderPlan.next(state.items) else null
    }
    val sections = remember(state.items, now, onlyMine, next) {
        val visible = state.items.filter {
            it.id != next?.id && (!onlyMine || it.forMe || (it.status == "suggested" && it.assignee == "unknown"))
        }
        TodoGrouping.group(visible, now)
    }
    val pending = sections.firstOrNull { it.group == TodoGroup.SUGGESTED }?.items?.size ?: 0

    fun act(target: TodoItem, complete: Boolean) {
        if (busy) return
        busy = true
        val app = context.applicationContext
        scope.launch {
            val feedback = withContext(Dispatchers.IO) {
                val store = container.todoStore
                // The server may have assigned an ID or revised a deadline while the dialog was open.
                val item = store.items().firstOrNull { it.reminderKey == target.reminderKey }
                if (item == null || !ReminderPlan.active(item) || item.title != target.title ||
                    item.dueAt != target.dueAt || item.dueDate != target.dueDate) {
                    return@withContext "待办有变化，请重新核对"
                }
                runCatching {
                    when {
                        complete -> {
                            store.localStatus(item.id, "complete")
                            TodoSyncScheduler.enqueue(app)
                            "已完成，可在已完成列表中重新打开"
                        }
                        !Reminders.enabled(app) -> "请先开启待办通知"
                        !Reminders.canSnooze(item) -> "距截止不足 10 分钟，保留原提醒"
                        else -> {
                            Reminders.later(app, item)
                            if (Reminders.exact(app)) "已设为 10 分钟后提醒" else "已设为约 10 分钟后提醒，系统可能延迟"
                        }
                    }
                }.getOrDefault("操作未完成，请核对待办和提醒设置")
            }
            busy = false
            Toast.makeText(app, feedback, Toast.LENGTH_SHORT).show()
        }
    }

    completing?.let { task ->
        AlertDialog(
            onDismissRequest = { completing = null },
            title = { Text("这件事已经办完了吗？") },
            text = { Text(task.title) },
            confirmButton = {
                TextButton(onClick = {
                    completing = null
                    act(task, complete = true)
                }) { Text("标为已完成") }
            },
            dismissButton = { TextButton(onClick = { completing = null }) { Text("取消") } },
        )
    }

    Box(modifier = Modifier.fillMaxSize()) {
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 96.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            item {
                Column {
                    Text(
                        "待办",
                        style = MaterialTheme.typography.headlineMedium,
                        fontWeight = FontWeight.Bold,
                    )
                    Text(
                        if (pending > 0) "有 $pending 件待确认，点开核对后再提醒" else "按截止时间整理，点开可查看消息依据",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            if (next != null) {
                item(key = "next-action") {
                    NextActionCard(
                        todo = next,
                        now = now,
                        onOpen = { onOpenTodo(next.id) },
                        onComplete = { completing = next },
                        onLater = { act(next, complete = false) },
                        canSnooze = notifications && Reminders.canSnooze(next),
                        busy = busy,
                    )
                }
            }
            if (mainPhone && (!notifications || !exact)) {
                item(key = "reminder-settings") { ReminderSettings(notifications) }
            }
            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("我的和待确认", style = MaterialTheme.typography.bodySmall)
                        Switch(
                            checked = onlyMine,
                            onCheckedChange = { onlyMine = it },
                            modifier = Modifier.padding(start = 6.dp),
                        )
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (state.pendingOps.isNotEmpty()) {
                            Text(
                                "${state.pendingOps.size} 项待同步",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.error,
                            )
                        }
                        IconButton(onClick = { scope.launch { TodoSyncScheduler.enqueue(context) } }) {
                            Icon(Icons.Filled.Refresh, contentDescription = "同步")
                        }
                    }
                }
            }
            if (state.supportsPhoneActions == false && state.pendingOps.any { it.body?.containsKey("source_client_msg_id") == true }) {
                item {
                    Text("聊天待办已保留在手机上，仍会本地提醒。更新服务器后可合并电脑结果。",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            if (sections.isEmpty() && next == null) {
                item {
                    Card(
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.surface
                        )
                    ) {
                        Text(
                            if (mainPhone) "暂时没有要办的事。可用右下角的加号新建，也可以在设置中选择聊天会话，收到通知后由手机识别。"
                            else "暂无待办。此设备仅采集消息，提醒会发到主手机。",
                            modifier = Modifier.padding(20.dp),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
            sections.forEach { section ->
                item(key = section.group.name) {
                    Text(
                        "${section.group.label} · ${section.items.size}",
                        style = MaterialTheme.typography.titleSmall,
                        color = if (section.group == TodoGroup.OVERDUE) {
                            MaterialTheme.colorScheme.error
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                        modifier = Modifier.padding(top = 10.dp, bottom = 2.dp),
                    )
                }
                items(section.items, key = { it.id }) { todo ->
                    TodoCard(
                        todo = todo,
                        overdue = section.group == TodoGroup.OVERDUE,
                        onClick = { onOpenTodo(todo.id) },
                    )
                }
            }
        }
        FloatingActionButton(
            onClick = onCreate,
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .padding(20.dp),
        ) {
            Icon(Icons.Filled.Add, contentDescription = "新建待办")
        }
    }
}

@Composable
private fun ReminderSettings(notifications: Boolean) {
    val context = LocalContext.current
    val packageUri = Uri.fromParts("package", context.packageName, null)
    Card(
        modifier = Modifier.fillMaxWidth().clickable {
            val settings = if (notifications && Build.VERSION.SDK_INT >= 31) {
                Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, packageUri)
            } else {
                Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
            }
            runCatching { context.startActivity(settings) }.recoverCatching {
                context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, packageUri))
            }.onFailure {
                Toast.makeText(context, "请在系统设置中检查应用权限", Toast.LENGTH_LONG).show()
            }
        },
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
    ) {
        Text(
            if (!notifications) "待办通知已关闭，点此开启「临近截止与紧急变更」通知。"
            else "提醒可能延迟。点此允许「闹钟和提醒」，让手机准时通知。",
            modifier = Modifier.padding(12.dp),
            style = MaterialTheme.typography.bodyMedium,
        )
    }
}

private fun TodoItem.deadlineLabel(): String {
    val due = ReminderPlan.due(this)
    return if (due != null) {
        Instant.ofEpochMilli(due).atZone(ZoneId.systemDefault()).format(DateTimeFormatter.ofPattern("M月d日 HH:mm"))
    } else dueDate?.takeIf { it.isNotBlank() } ?: dueText
}

@Composable
private fun NextActionCard(
    todo: TodoItem,
    now: ZonedDateTime,
    onOpen: () -> Unit,
    onComplete: () -> Unit,
    onLater: () -> Unit,
    canSnooze: Boolean,
    busy: Boolean,
) {
    val left = ReminderPlan.due(todo)?.minus(now.toInstant().toEpochMilli())
    val pastDay = left == null && todo.dueDate?.let {
        runCatching { LocalDate.parse(it).isBefore(now.toLocalDate()) }.getOrDefault(false)
    } == true
    val label = when {
        pastDay -> "已逾期 · ${todo.deadlineLabel()}"
        left == null -> todo.deadlineLabel().ifBlank { "未定时间" }
        left <= 0 -> "已逾期 · ${todo.deadlineLabel()}"
        left <= 3_600_000 -> "还剩 ${(left + 59_999) / 60_000} 分钟 · ${todo.deadlineLabel()}"
        else -> todo.deadlineLabel()
    }
    val urgent = pastDay || (left != null && left <= 900_000)
    Card(
        modifier = Modifier.fillMaxWidth().clickable(onClick = onOpen),
        colors = CardDefaults.cardColors(containerColor = if (urgent) MaterialTheme.colorScheme.errorContainer
            else MaterialTheme.colorScheme.primaryContainer),
    ) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("下一件事  ·  $label", style = MaterialTheme.typography.labelLarge)
            Text(todo.title, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold,
                maxLines = 3, overflow = TextOverflow.Ellipsis)
            val source = listOfNotNull(todo.sourceTitle, todo.detail.takeIf { it.isNotBlank() }).joinToString(" · ")
            if (source.isNotBlank()) {
                Text(source, style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = onComplete, enabled = !busy) { Text("已完成") }
                if (canSnooze) {
                    TextButton(onClick = onLater, enabled = !busy) { Text("10 分钟后提醒") }
                }
            }
        }
    }
}

@Composable
private fun TodoCard(todo: TodoItem, overdue: Boolean, onClick: () -> Unit) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
    ) {
        Row(modifier = Modifier.padding(14.dp), verticalAlignment = Alignment.Top) {
            Box(
                modifier = Modifier
                    .padding(top = 5.dp)
                    .size(8.dp)
                    .background(
                        when (todo.priority) {
                            "high" -> MaterialTheme.colorScheme.error
                            "low" -> MaterialTheme.colorScheme.outline
                            else -> MaterialTheme.colorScheme.primary
                        },
                        androidx.compose.foundation.shape.CircleShape,
                    )
            )
            Spacer(Modifier.size(10.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    todo.title,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                val meta = buildList {
                    todo.deadlineLabel().takeIf { it.isNotBlank() }?.let { add(it) }
                    if (todo.dueInferred) add("按消息时间推算")
                    if (todo.sourceTitle != null) add(todo.sourceTitle)
                }
                if (meta.isNotEmpty()) {
                    Text(
                        meta.joinToString(" · "),
                        style = MaterialTheme.typography.bodySmall,
                        color = if (overdue) MaterialTheme.colorScheme.error else
                            MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (todo.suggestedDone) {
                    Text(
                        "聊天中提示可能已完成",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.tertiary,
                    )
                }
            }
        }
    }
}
