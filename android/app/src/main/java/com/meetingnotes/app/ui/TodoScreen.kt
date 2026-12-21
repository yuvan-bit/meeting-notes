package com.meetingnotes.app.ui

import com.meetingnotes.app.ui.theme.AdaptiveShape
import com.meetingnotes.app.ui.theme.LocalCutawayUi
import com.meetingnotes.app.ui.cutaway.CutawayTodoContent

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CalendarToday
import androidx.compose.material.icons.filled.CheckCircleOutline
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.TaskAlt
import androidx.compose.material.icons.filled.WarningAmber
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Surface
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
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.meetingnotes.app.MeetingApp
import com.meetingnotes.app.data.TodoGroup
import com.meetingnotes.app.data.TodoGrouping
import com.meetingnotes.app.data.TodoItem
import com.meetingnotes.app.data.belongsInMyList
import com.meetingnotes.app.personal.ReminderPlan
import com.meetingnotes.app.personal.Reminders
import com.meetingnotes.app.personal.ProminencePlan
import com.meetingnotes.app.personal.TodoDeadline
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
    val largeFontScale = LocalDensity.current.fontScale >= 1.5f
    val state by container.todoStore.state.collectAsState()
    val storageIssue by container.todoStore.storageIssue.collectAsState()
    if (storageIssue != null) {
        Column(Modifier.fillMaxSize().padding(24.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Text("待办暂不可用", style = MaterialTheme.typography.headlineMedium)
            Icon(Icons.Filled.WarningAmber, contentDescription = null, tint = MaterialTheme.colorScheme.error)
            Text(storageIssue.orEmpty(), color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        return
    }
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
            it.id != next?.id && (!onlyMine || it.belongsInMyList())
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
                    item.dueAt != target.dueAt || item.dueDate != target.dueDate || item.dueTimezone != target.dueTimezone) {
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

    if (LocalCutawayUi.current) {
        CutawayTodoContent(
            sections = sections,
            next = next,
            now = now,
            onlyMine = onlyMine,
            pendingSync = state.pendingOps.size,
            mainPhone = mainPhone,
            notifications = notifications,
            exact = exact,
            busy = busy,
            canSnooze = next?.let { notifications && Reminders.canSnooze(it) } == true,
            legacyPhoneActions = state.supportsPhoneActions == false &&
                state.pendingOps.any { it.body?.containsKey("source_client_msg_id") == true },
            onOnlyMineChange = { onlyMine = it },
            onOpenTodo = onOpenTodo,
            onCreate = onCreate,
            onImport = { context.startActivity(Intent(context, ShareActivity::class.java)) },
            onSync = { TodoSyncScheduler.enqueue(context) },
            onCompleteNext = { completing = next },
            onSnoozeNext = { next?.let { act(it, complete = false) } },
            onReminderSettings = {
                val packageUri = Uri.fromParts("package", context.packageName, null)
                val intent = if (notifications && Build.VERSION.SDK_INT >= 31) {
                    Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, packageUri)
                } else {
                    Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                        .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
                }
                runCatching { context.startActivity(intent) }.recoverCatching {
                    context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, packageUri))
                }.onFailure {
                    Toast.makeText(context, "请在系统设置中检查应用权限", Toast.LENGTH_LONG).show()
                }
            },
        )
        return
    }

    Box(modifier = Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 22.dp, bottom = 108.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item {
                if (largeFontScale) {
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            "今日安排",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.primary,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Text(
                            "待办",
                            style = MaterialTheme.typography.headlineLarge,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onBackground,
                        )
                        Text(
                            if (pending > 0) "$pending 件需要你确认" else "按时间顺序，下一步一目了然",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.End,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            TodoDateBadge()
                            IconButton(onClick = onCreate) {
                                Icon(Icons.Filled.Add, contentDescription = "新建待办")
                            }
                        }
                    }
                } else {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                            Text(
                                "今日安排",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.primary,
                                fontWeight = FontWeight.SemiBold,
                            )
                            Text(
                                "待办",
                                style = MaterialTheme.typography.headlineLarge,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.onBackground,
                            )
                            Text(
                                if (pending > 0) "$pending 件需要你确认" else "按时间顺序，下一步一目了然",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            TodoDateBadge()
                            IconButton(onClick = onCreate) {
                                Icon(Icons.Filled.Add, contentDescription = "新建待办")
                            }
                        }
                    }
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
            if (mainPhone) {
                item(key = "chat-image-import") {
                    OutlinedButton(
                        onClick = { context.startActivity(Intent(context, ShareActivity::class.java)) },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Icon(Icons.Filled.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.size(8.dp))
                        Text("从聊天图片或文字补录")
                    }
                }
            }
            item {
                Surface(shape = AdaptiveShape(RoundedCornerShape(18.dp)), color = MaterialTheme.colorScheme.surface, tonalElevation = 1.dp) {
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).toggleable(
                                value = onlyMine,
                                role = Role.Switch,
                                onValueChange = { onlyMine = it },
                            ),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Column(
                                modifier = Modifier.weight(1f).padding(end = 12.dp),
                                verticalArrangement = Arrangement.spacedBy(2.dp),
                            ) {
                                Text(
                                    "只看我的和待确认",
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.SemiBold,
                                )
                                Text(
                                    if (onlyMine) "待确认事项须有与你相关的依据" else "显示所有分配状态",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            Switch(checked = onlyMine, onCheckedChange = null)
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.End,
                        ) {
                            if (state.pendingOps.isNotEmpty()) {
                                Surface(color = MaterialTheme.colorScheme.errorContainer, shape = CircleShape) {
                                    Text(
                                        "${state.pendingOps.size} 待同步",
                                        modifier = Modifier.padding(horizontal = 9.dp, vertical = 5.dp),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onErrorContainer,
                                    )
                                }
                            }
                            IconButton(onClick = { scope.launch { TodoSyncScheduler.enqueue(context) } }) {
                                Icon(Icons.Filled.Refresh, contentDescription = "同步待办")
                            }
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
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = AdaptiveShape(RoundedCornerShape(24.dp)),
                        color = MaterialTheme.colorScheme.surfaceVariant,
                    ) {
                        Column(modifier = Modifier.padding(22.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            Surface(color = MaterialTheme.colorScheme.primaryContainer, shape = CircleShape) {
                                Icon(
                                    Icons.Filled.TaskAlt,
                                    contentDescription = null,
                                    modifier = Modifier.padding(12.dp).size(26.dp),
                                    tint = MaterialTheme.colorScheme.onPrimaryContainer,
                                )
                            }
                            Text("今天暂时清爽", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
                            Text(
                                if (mainPhone) "有新的事情时会整理在这里。也可以直接新建一项，设好截止时间后继续手头的事。"
                                else "此设备负责采集消息，提醒会发送到主手机。",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            if (mainPhone) TextButton(onClick = onCreate) { Text("新建一项") }
                        }
                    }
                }
            }
            sections.forEach { section ->
                item(key = section.group.name) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Box(
                            Modifier.size(8.dp).background(
                                if (section.group == TodoGroup.OVERDUE) MaterialTheme.colorScheme.error
                                else MaterialTheme.colorScheme.primary,
                                CircleShape,
                            ),
                        )
                        Text(
                            section.group.label,
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = if (section.group == TodoGroup.OVERDUE) MaterialTheme.colorScheme.error
                            else MaterialTheme.colorScheme.onSurface,
                        )
                        Text("${section.items.size}", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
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
    }
}

@Composable
private fun TodoDateBadge() {
    Surface(shape = AdaptiveShape(RoundedCornerShape(18.dp)), color = MaterialTheme.colorScheme.secondaryContainer) {
        Column(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            Icon(
                Icons.Filled.CalendarToday,
                contentDescription = null,
                modifier = Modifier.size(18.dp),
                tint = MaterialTheme.colorScheme.onSecondaryContainer,
            )
            Text(
                LocalDate.now().format(DateTimeFormatter.ofPattern("M月d日")),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSecondaryContainer,
            )
        }
    }
}

@Composable
private fun ReminderSettings(notifications: Boolean) {
    val context = LocalContext.current
    val packageUri = Uri.fromParts("package", context.packageName, null)
    Card(
        modifier = Modifier.fillMaxWidth().clickable(role = Role.Button) {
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
        shape = AdaptiveShape(RoundedCornerShape(16.dp)),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.tertiaryContainer),
    ) {
        Text(
            if (!notifications) "待办通知已关闭，点此开启「临近截止与紧急变更」通知。"
            else "提醒可能延迟。点此允许「闹钟和提醒」，让手机准时通知。",
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onTertiaryContainer,
        )
    }
}

private fun TodoItem.deadlineLabel(): String {
    val due = ReminderPlan.due(this)
    return if (due != null) {
        Instant.ofEpochMilli(due).atZone(ZoneId.systemDefault()).format(DateTimeFormatter.ofPattern("M月d日 HH:mm"))
    } else dueDate?.takeIf { it.isNotBlank() }?.let { date ->
        date + dueTimezone?.takeIf { it != ZoneId.systemDefault().id }?.let { " · $it" }.orEmpty()
    } ?: dueText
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
    val prominent = ProminencePlan.active(todo, now.toInstant())
    val pastDay = left == null && TodoDeadline.dateEnd(todo, now.zone)?.let { now.toInstant() >= it } == true
    val label = when {
        pastDay -> "已逾期 · ${todo.deadlineLabel()}"
        left == null -> todo.deadlineLabel().ifBlank { "未定时间" }
        left <= 0 -> "已逾期 · ${todo.deadlineLabel()}"
        left <= 3_600_000 -> "还剩 ${(left + 59_999) / 60_000} 分钟 · ${todo.deadlineLabel()}"
        else -> todo.deadlineLabel()
    }
    val urgent = pastDay || (left != null && left <= 900_000)
    val containerColor = if (prominent) MaterialTheme.colorScheme.tertiaryContainer else if (urgent) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.primaryContainer
    val contentColor = if (prominent) MaterialTheme.colorScheme.onTertiaryContainer else if (urgent) MaterialTheme.colorScheme.onErrorContainer else MaterialTheme.colorScheme.onPrimaryContainer
    Card(
        modifier = Modifier.fillMaxWidth().clickable(role = Role.Button, onClick = onOpen),
        shape = AdaptiveShape(RoundedCornerShape(24.dp)),
        colors = CardDefaults.cardColors(containerColor = containerColor),
    ) {
        Column(modifier = Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Icon(
                    if (urgent) Icons.Filled.WarningAmber else Icons.Filled.Schedule,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                    tint = contentColor,
                )
                Text(
                    if (prominent) "录音待办 · 持续醒目" else if (urgent) "优先处理" else "下一件事",
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                    color = contentColor,
                )
            }
            Text(
                todo.title,
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
                color = contentColor,
            )
            Surface(color = MaterialTheme.colorScheme.surface.copy(alpha = 0.78f), shape = AdaptiveShape(RoundedCornerShape(12.dp))) {
                Row(
                    modifier = Modifier.padding(horizontal = 11.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(7.dp),
                ) {
                    Icon(
                        Icons.Filled.CalendarToday,
                        contentDescription = null,
                        modifier = Modifier.size(15.dp),
                        tint = if (urgent) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
                    )
                    Text(label, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurface)
                }
            }
            val source = listOfNotNull(todo.sourceTitle, todo.detail.takeIf { it.isNotBlank() }).joinToString(" · ")
            if (source.isNotBlank()) {
                Text(source, style = MaterialTheme.typography.bodySmall, maxLines = 2,
                    overflow = TextOverflow.Ellipsis, color = contentColor.copy(alpha = 0.82f))
            }
            Row(horizontalArrangement = Arrangement.spacedBy(9.dp)) {
                Button(onClick = onComplete, enabled = !busy) {
                    Icon(Icons.Filled.CheckCircleOutline, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.size(6.dp))
                    Text("完成")
                }
                if (canSnooze) {
                    TextButton(onClick = onLater, enabled = !busy) { Text("10 分钟后提醒") }
                }
            }
        }
    }
}

@Composable
private fun TodoCard(todo: TodoItem, overdue: Boolean, onClick: () -> Unit) {
    val prominent = ProminencePlan.active(todo)
    val accent = when {
        overdue -> MaterialTheme.colorScheme.error
        todo.priority == "high" -> MaterialTheme.colorScheme.tertiary
        todo.priority == "low" -> MaterialTheme.colorScheme.outline
        else -> MaterialTheme.colorScheme.primary
    }
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(role = Role.Button, onClick = onClick),
        shape = AdaptiveShape(RoundedCornerShape(18.dp)),
        colors = CardDefaults.cardColors(containerColor = if (prominent) MaterialTheme.colorScheme.tertiaryContainer else MaterialTheme.colorScheme.surface),
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 15.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Surface(color = accent.copy(alpha = 0.13f), shape = CircleShape) {
                    Text(
                        if (prominent) "录音待办 · 持续醒目" else if (overdue) "已逾期" else when (todo.priority) {
                            "high" -> "优先"
                            "low" -> "稍后"
                            else -> "待办"
                        },
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                        style = MaterialTheme.typography.labelSmall,
                        color = accent,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
                if (todo.dueInferred) {
                    Text("推算时间", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            Text(
                todo.title,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
            )
            Row(verticalAlignment = Alignment.Top, horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                Icon(
                    Icons.Filled.CalendarToday,
                    contentDescription = null,
                    modifier = Modifier.padding(top = 1.dp).size(16.dp),
                    tint = if (overdue) accent else MaterialTheme.colorScheme.primary,
                )
                Text(
                    todo.deadlineLabel().ifBlank { "未设截止时间" },
                    style = MaterialTheme.typography.bodySmall,
                    color = if (overdue) accent else MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (!todo.sourceTitle.isNullOrBlank()) {
                Text(
                    todo.sourceTitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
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
