package com.meetingnotes.app.ui.cutaway

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CalendarToday
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.foundation.selection.toggleable
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import com.meetingnotes.app.data.TodoGroup
import com.meetingnotes.app.data.TodoItem
import com.meetingnotes.app.data.TodoSection
import com.meetingnotes.app.personal.ProminencePlan
import com.meetingnotes.app.personal.ReminderPlan
import com.meetingnotes.app.personal.TodoDeadline
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter

@Composable
@OptIn(ExperimentalLayoutApi::class)
fun CutawayTodoContent(
    sections: List<TodoSection>,
    next: TodoItem?,
    now: ZonedDateTime,
    onlyMine: Boolean,
    pendingSync: Int,
    mainPhone: Boolean,
    notifications: Boolean,
    exact: Boolean,
    busy: Boolean,
    canSnooze: Boolean,
    legacyPhoneActions: Boolean,
    onOnlyMineChange: (Boolean) -> Unit,
    onOpenTodo: (String) -> Unit,
    onCreate: () -> Unit,
    onImport: () -> Unit,
    onSync: () -> Unit,
    onCompleteNext: () -> Unit,
    onSnoozeNext: () -> Unit,
    onReminderSettings: () -> Unit,
) {
    val ink = MaterialTheme.colorScheme.onBackground
    val line = ink.copy(alpha = .28f)
    val pending = sections.firstOrNull { it.group == TodoGroup.SUGGESTED }?.items?.size ?: 0
    LazyColumn(
        Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background),
        contentPadding = PaddingValues(start = 22.dp, end = 22.dp, top = 18.dp, bottom = 32.dp),
    ) {
        item(key = "top") {
            CutawayCaption("05 / 今日")
            BoxWithConstraints(Modifier.fillMaxWidth().padding(top = 16.dp, bottom = 15.dp)) {
                val availableWidth = maxWidth
                val largeType = LocalDensity.current.fontScale >= 1.5f
                Column(Modifier.fillMaxWidth()) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                "待办",
                                fontSize = if (availableWidth < 340.dp || largeType) 44.sp else 52.sp,
                                lineHeight = 1.08.em,
                                fontWeight = FontWeight.Black,
                                letterSpacing = (-3).sp,
                            )
                            Text(
                                "${now.format(DateTimeFormatter.ofPattern("MM.dd"))}  /  ${now.dayOfWeek.name.take(3)}",
                                Modifier.padding(top = 5.dp),
                                fontFamily = FontFamily.Monospace,
                                fontSize = 12.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Column(horizontalAlignment = Alignment.End) {
                            CutawayCaption("未完成", color = ink)
                            Text(
                                sections.sumOf { it.items.size }.toString().padStart(2, '0'),
                                fontSize = if (largeType) 32.sp else 40.sp,
                                lineHeight = 48.sp,
                                fontFamily = FontFamily.Serif,
                            )
                            if (pending > 0) CutawayCaption("待确认 $pending", color = MaterialTheme.colorScheme.error)
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                    CutawayRule()
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Row(
                            Modifier.weight(1f).heightIn(min = 52.dp)
                                .semantics { role = Role.Switch; contentDescription = "只看我的和待确认" }
                                .toggleable(value = onlyMine, role = Role.Switch, onValueChange = onOnlyMineChange),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(if (onlyMine) "我的范围" else "全部事项", style = MaterialTheme.typography.labelLarge)
                            Switch(checked = onlyMine, onCheckedChange = null,
                                modifier = Modifier.padding(start = 8.dp).size(width = 42.dp, height = 26.dp))
                        }
                        TextButton(onClick = onCreate) {
                            Icon(Icons.Filled.Add, null, Modifier.size(19.dp))
                            Text("新建")
                        }
                    }
                    CutawayRule()
                }
            }
        }
        if (next != null) {
            item(key = "next-specimen") {
                NextTaskSpecimen(
                    todo = next,
                    now = now,
                    busy = busy,
                    canSnooze = canSnooze,
                    onOpen = { onOpenTodo(next.id) },
                    onComplete = onCompleteNext,
                    onSnooze = onSnoozeNext,
                )
            }
        }
        if (mainPhone && (!notifications || !exact)) {
            item(key = "reminder-permission") {
                Column(
                    Modifier.fillMaxWidth().clickable(role = Role.Button, onClick = onReminderSettings)
                        .heightIn(min = 60.dp).padding(vertical = 15.dp),
                ) {
                    CutawayCaption("提醒权限")
                    Text(
                        if (!notifications) "通知已关闭 · 打开系统设置"
                        else "精确提醒未启用 · 检查闹钟权限",
                        Modifier.padding(top = 5.dp), style = MaterialTheme.typography.bodySmall,
                    )
                }
                CutawayRule()
            }
        }
        if (mainPhone) {
            item(key = "quick-tools") {
                FlowRow(
                    modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.Center,
                ) {
                    TextButton(onClick = onImport) {
                        Icon(Icons.Filled.Add, null, Modifier.size(17.dp))
                        Text("聊天补录")
                    }
                    if (pendingSync > 0) {
                        CutawayCaption("$pendingSync 待同步", Modifier.align(Alignment.CenterVertically))
                    }
                    TextButton(onClick = onSync) {
                        Icon(Icons.Filled.Refresh, "同步", Modifier.size(17.dp))
                    }
                }
                CutawayRule()
            }
        }
        if (legacyPhoneActions) {
            item(key = "legacy-actions") {
                Text(
                    "聊天待办已保留在手机上，仍会本地提醒。更新服务器后可合并电脑结果。",
                    Modifier.padding(vertical = 14.dp), style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        if (sections.isEmpty() && next == null) {
            item(key = "empty") {
                Column(Modifier.fillMaxWidth().padding(top = 32.dp, bottom = 40.dp)) {
                    Text("—", fontSize = 50.sp, fontFamily = FontFamily.Serif)
                    Text("无待处理信号", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                    Text(
                        if (mainPhone) "今天暂时清爽。" else "采集设备的提醒由主手机发送。",
                        Modifier.padding(top = 8.dp), style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (mainPhone) TextButton(onClick = onCreate) { Text("新建一项") }
                }
            }
        }
        sections.forEach { section ->
            item(key = "group-${section.group.name}") {
                Row(
                    Modifier.fillMaxWidth().padding(top = 18.dp, bottom = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    CutawayCaption("${section.group.ordinal + 1}".padStart(2, '0'))
                    Spacer(Modifier.width(10.dp))
                    Text(section.group.label, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                    Spacer(Modifier.weight(1f))
                    CutawayCaption("${section.items.size}")
                }
                CutawayRule()
            }
            items(section.items, key = { "todo-${it.id}" }) { todo ->
                TimelineTaskRow(
                    todo = todo,
                    group = section.group,
                    onClick = { onOpenTodo(todo.id) },
                )
            }
        }
    }
}

@Composable
@OptIn(ExperimentalLayoutApi::class)
private fun NextTaskSpecimen(
    todo: TodoItem,
    now: ZonedDateTime,
    busy: Boolean,
    canSnooze: Boolean,
    onOpen: () -> Unit,
    onComplete: () -> Unit,
    onSnooze: () -> Unit,
) {
    val paper = CutawayPalette.Paper
    val muted = paper.copy(alpha = .76f)
    val urgent = Color(0xFFFFB59F)
    val left = ReminderPlan.due(todo)?.minus(now.toInstant().toEpochMilli())
    val prominent = ProminencePlan.active(todo, now.toInstant())
    val overdue = left != null && left <= 0 || (left == null && TodoDeadline.dateEnd(todo, now.zone)?.let { now.toInstant() >= it } == true)
    val deadline = when {
        overdue -> "已逾期 · ${cutawayDeadlineLabel(todo)}"
        left != null && left <= 3_600_000 -> "剩 ${(left + 59_999) / 60_000} 分 · ${cutawayDeadlineLabel(todo)}"
        else -> cutawayDeadlineLabel(todo).ifBlank { "未定时间" }
    }
    Column(
        Modifier.fillMaxWidth().background(CutawayPalette.Dark).clickable(role = Role.Button, onClick = onOpen)
            .padding(horizontal = 18.dp, vertical = 17.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            CutawayCaption(
                if (prominent) "持续醒目" else if (overdue) "优先 · 已逾期" else "优先事项",
                Modifier.weight(1f),
                color = if (overdue) urgent else muted,
            )
            Icon(Icons.Filled.Schedule, null, tint = paper, modifier = Modifier.size(18.dp))
        }
        Text(
            todo.title,
            fontSize = 24.sp,
            lineHeight = 31.sp,
            fontWeight = FontWeight.Bold,
            color = paper,
            maxLines = 3,
            overflow = TextOverflow.Ellipsis,
        )
        val urgency = left?.let { (1f - it.toFloat() / (48f * 60f * 60f * 1000f)).coerceIn(0f, 1f) } ?: 0f
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(
                deadline,
                Modifier.weight(1f),
                style = MaterialTheme.typography.labelMedium,
                fontFamily = FontFamily.Monospace,
                color = if (overdue) urgent else muted,
            )
            CutawayIris(
                Modifier.size(52.dp),
                active = overdue || left != null && left <= 6 * 60 * 60 * 1000L,
                dark = true,
                progress = urgency,
                rayLength = .38f,
            )
        }
        val source = listOfNotNull(todo.sourceTitle, todo.detail.takeIf { it.isNotBlank() }).joinToString(" · ")
        if (source.isNotBlank()) {
            Text(source, style = MaterialTheme.typography.bodySmall, maxLines = 2,
                overflow = TextOverflow.Ellipsis, color = muted)
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.Center) {
            TextButton(onClick = onComplete, enabled = !busy) {
                Icon(Icons.Filled.Check, null, Modifier.size(17.dp), tint = paper)
                Text("完成", color = paper)
            }
            if (canSnooze) TextButton(onClick = onSnooze, enabled = !busy) {
                Text("10 分钟后提醒", color = paper)
            }
        }
    }
    Spacer(Modifier.height(18.dp))
}

@Composable
private fun TimelineTaskRow(todo: TodoItem, group: TodoGroup, onClick: () -> Unit) {
    val ink = MaterialTheme.colorScheme.onBackground
    val overdue = group == TodoGroup.OVERDUE
    val prominent = ProminencePlan.active(todo)
    val accent = when {
        overdue -> MaterialTheme.colorScheme.error
        todo.priority == "high" -> Color(0xFFE4572E)
        prominent -> Color(0xFF2A9D8F)
        else -> ink
    }
    Row(
        Modifier.fillMaxWidth().clickable(role = Role.Button, onClick = onClick)
            .drawBehind {
                val x = 12.dp.toPx()
                drawLine(ink.copy(alpha = .28f), Offset(x, 0f), Offset(x, size.height), 1.dp.toPx())
                drawCircle(accent, 3.dp.toPx(), Offset(x, 24.dp.toPx()))
                drawLine(ink.copy(alpha = .2f), Offset(29.dp.toPx(), size.height), Offset(size.width, size.height), 1.dp.toPx())
            }
            .heightIn(min = 76.dp)
            .padding(start = 31.dp, end = 1.dp, top = 13.dp, bottom = 13.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(5.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                CutawayCaption(
                    when {
                        todo.suggestedDone -> "建议已完成"
                        todo.status == "suggested" -> "待确认"
                        prominent -> "持续醒目"
                        overdue -> "逾期"
                        todo.priority == "high" -> "优先"
                        todo.priority == "low" -> "稍后"
                        else -> "记录"
                    },
                    color = accent,
                )
                if (todo.dueInferred) {
                    CutawayCaption(" · 推算", color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            Text(todo.title, fontSize = 19.sp, lineHeight = 26.sp, fontWeight = FontWeight.Medium,
                maxLines = 3, overflow = TextOverflow.Ellipsis)
            Text(
                buildList {
                    add(cutawayDeadlineLabel(todo).ifBlank { "未设截止时间" })
                    todo.sourceTitle?.takeIf { it.isNotBlank() }?.let(::add)
                }.joinToString(" · "),
                style = MaterialTheme.typography.labelSmall,
                fontFamily = FontFamily.Monospace,
                color = if (overdue) accent else MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (todo.suggestedDone) {
            CutawayCaption("提示完成", Modifier.padding(start = 4.dp, top = 3.dp), color = accent)
        }
    }
}

private fun cutawayDeadlineLabel(todo: TodoItem): String {
    val due = ReminderPlan.due(todo)
    return if (due != null) {
        Instant.ofEpochMilli(due).atZone(ZoneId.systemDefault())
            .format(DateTimeFormatter.ofPattern("M月d日 HH:mm"))
    } else {
        todo.dueDate?.takeIf { it.isNotBlank() }?.let { date ->
            date + todo.dueTimezone?.takeIf { it != ZoneId.systemDefault().id }?.let { " · $it" }.orEmpty()
        } ?: todo.dueText
    }
}
