package com.meetingnotes.app.ui

import android.app.DatePickerDialog
import android.app.TimePickerDialog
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AccessTime
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.CalendarToday
import androidx.compose.material.icons.filled.EventAvailable
import androidx.compose.material.icons.filled.Flag
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.unit.dp
import com.meetingnotes.app.MeetingApp
import com.meetingnotes.app.data.TodoItem
import com.meetingnotes.app.data.TodoUpdateRequest
import com.meetingnotes.app.sync.TodoSyncScheduler
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter

@Composable
fun TodoEditScreen(
    todoId: String?,
    onDone: () -> Unit,
) {
    val context = LocalContext.current
    val container = (context.applicationContext as MeetingApp).container
    val state by container.todoStore.state.collectAsState()
    val key = remember(todoId) { state.items.firstOrNull { it.id == todoId }?.reminderKey ?: todoId }
    val existing = state.items.firstOrNull { it.id == todoId || it.reminderKey == key }
    if (todoId != null && existing == null) {
        Column(
            modifier = Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text("待办已不存在", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold)
            Text("返回列表后可以继续处理其他任务。", color = MaterialTheme.colorScheme.onSurfaceVariant)
            OutlinedButton(onClick = onDone) { Text("返回列表") }
        }
        return
    }
    var title by remember(todoId) { mutableStateOf(existing?.title.orEmpty()) }
    var detail by remember(todoId) { mutableStateOf(existing?.detail.orEmpty()) }
    var priority by remember(todoId) { mutableStateOf(existing?.priority ?: "normal") }
    val initialDue = remember(todoId) { parseDue(existing) }
    var useDate by remember(todoId) { mutableStateOf(initialDue.first != null) }
    var useTime by remember(todoId) { mutableStateOf(initialDue.second != null) }
    var date by remember(todoId) { mutableStateOf(initialDue.first) }
    var time by remember(todoId) { mutableStateOf(initialDue.second) }
    val scheme = MaterialTheme.colorScheme

    fun chooseDate() {
        val current = date ?: LocalDate.now()
        DatePickerDialog(
            context,
            { _, year, month, day ->
                date = LocalDate.of(year, month + 1, day)
                useDate = true
            },
            current.year,
            current.monthValue - 1,
            current.dayOfMonth,
        ).show()
    }

    fun chooseTime() {
        val current = time ?: LocalTime.of(18, 0)
        TimePickerDialog(
            context,
            { _, hour, minute ->
                time = LocalTime.of(hour, minute)
                useTime = true
                useDate = true
            },
            current.hour,
            current.minute,
            true,
        ).show()
    }

    fun save() {
        if (title.isBlank()) return
        val dueDate = if (useDate) date ?: LocalDate.now() else null
        val dueTime = if (useTime) time ?: LocalTime.of(18, 0) else null
        val dueAt = if (dueDate != null && dueTime != null) {
            dueDate.atTime(dueTime).atZone(ZoneId.systemDefault()).toInstant().toString()
        } else {
            null
        }
        val dueText = when {
            dueDate != null && dueTime != null -> "$dueDate ${dueTime.withSecond(0)}"
            dueDate != null -> dueDate.toString()
            else -> ""
        }
        val precision = when {
            dueAt != null -> "datetime"
            dueDate != null -> "date"
            else -> "none"
        }
        val current = existing
        if (current == null) {
            container.todoStore.localCreate(
                title = title.trim(),
                detail = detail.trim(),
                dueAt = dueAt,
                dueDate = dueDate?.toString(),
                dueText = dueText,
                duePrecision = precision,
                priority = priority,
            )
        } else {
            container.todoStore.localUpdate(
                current.id,
                TodoUpdateRequest(
                    title = title.trim(),
                    detail = detail.trim(),
                    priority = priority,
                ),
            )
            container.todoStore.localSchedule(
                current.id,
                dueAt = dueAt,
                dueDate = dueDate?.toString(),
                dueText = dueText,
                duePrecision = precision,
            )
        }
        TodoSyncScheduler.enqueue(context)
        onDone()
    }

    Column(modifier = Modifier.fillMaxSize().background(scheme.background)) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(start = 8.dp, end = 20.dp, top = 6.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onDone) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回") }
            Column(verticalArrangement = Arrangement.spacedBy(1.dp)) {
                Text(if (existing == null) "从这里开始" else "更新任务", style = MaterialTheme.typography.labelSmall, color = scheme.primary)
                Text(if (existing == null) "新建待办" else "编辑待办", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
            }
        }

        Column(
            modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(24.dp),
                colors = CardDefaults.cardColors(containerColor = scheme.surface),
            ) {
                Column(Modifier.fillMaxWidth().padding(17.dp), verticalArrangement = Arrangement.spacedBy(13.dp)) {
                    FormSectionHeading("任务内容", "先写清楚要做什么")
                    OutlinedTextField(
                        value = title,
                        onValueChange = { title = it.take(200) },
                        label = { Text("任务名称") },
                        placeholder = { Text("例如：提交课程作业") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(16.dp),
                    )
                    OutlinedTextField(
                        value = detail,
                        onValueChange = { detail = it.take(1000) },
                        label = { Text("补充说明（可选）") },
                        placeholder = { Text("记录地点、材料或其他细节") },
                        minLines = 2,
                        maxLines = 5,
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(16.dp),
                    )
                }
            }

            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(24.dp),
                colors = CardDefaults.cardColors(containerColor = scheme.surface),
            ) {
                Column(Modifier.fillMaxWidth().padding(17.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    FormSectionHeading("优先级", "用于安排先后顺序")
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Filled.Flag, contentDescription = null, tint = scheme.tertiary, modifier = Modifier.size(19.dp))
                        listOf("high" to "优先", "normal" to "普通", "low" to "稍后").forEach { (value, label) ->
                            FilterChip(selected = priority == value, onClick = { priority = value }, label = { Text(label) })
                        }
                    }
                }
            }

            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(24.dp),
                colors = CardDefaults.cardColors(containerColor = scheme.surface),
            ) {
                Column(Modifier.fillMaxWidth().padding(17.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    FormSectionHeading("截止时间", "只记录确定的日期或时刻")
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                        FilterChip(
                            selected = !useDate,
                            onClick = { useDate = false; useTime = false },
                            label = { Text("不设置") },
                        )
                        FilterChip(
                            selected = useDate && !useTime,
                            onClick = {
                                useDate = true
                                useTime = false
                                if (date == null) date = LocalDate.now()
                            },
                            label = { Text("日期") },
                        )
                        FilterChip(
                            selected = useDate && useTime,
                            onClick = {
                                useDate = true
                                useTime = true
                                if (date == null) date = LocalDate.now()
                                if (time == null) time = LocalTime.of(18, 0)
                            },
                            label = { Text("日期与时间") },
                        )
                    }
                    if (useDate) {
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(9.dp)) {
                            OutlinedButton(onClick = { chooseDate() }, modifier = Modifier.weight(1f)) {
                                Icon(Icons.Filled.CalendarToday, contentDescription = null, modifier = Modifier.size(17.dp))
                                Spacer(Modifier.size(7.dp))
                                Text(date?.format(DateTimeFormatter.ofPattern("M月d日")) ?: "选择日期")
                            }
                            if (useTime) {
                                OutlinedButton(onClick = { chooseTime() }, modifier = Modifier.weight(1f)) {
                                    Icon(Icons.Filled.AccessTime, contentDescription = null, modifier = Modifier.size(17.dp))
                                    Spacer(Modifier.size(7.dp))
                                    Text(time?.format(DateTimeFormatter.ofPattern("HH:mm")) ?: "18:00")
                                }
                            }
                        }
                        if (useTime && time == LocalTime.of(18, 0)) {
                            TextButton(onClick = { chooseTime() }, modifier = Modifier.align(Alignment.Start)) {
                                Text("修改提醒时刻")
                            }
                        }
                    } else {
                        Surface(color = scheme.surfaceVariant, shape = RoundedCornerShape(15.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(13.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(9.dp),
                            ) {
                                Icon(Icons.Filled.EventAvailable, contentDescription = null, tint = scheme.onSurfaceVariant)
                                Text("不设截止日期，稍后再安排", style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant)
                            }
                        }
                    }
                }
            }

            Text(
                "模糊时间可以写在补充说明中，避免误设精确提醒。",
                style = MaterialTheme.typography.bodySmall,
                color = scheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 3.dp),
            )
            Button(
                onClick = { save() },
                enabled = title.isNotBlank(),
                modifier = Modifier.fillMaxWidth().padding(top = 2.dp, bottom = 26.dp),
            ) {
                Text(if (existing == null) "保存待办" else "保存更改")
            }
        }
    }
}

@Composable
private fun FormSectionHeading(title: String, subtitle: String) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
        Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

private fun parseDue(todo: TodoItem?): Pair<LocalDate?, LocalTime?> {
    if (todo == null) return null to null
    val zone = ZoneId.systemDefault()
    val dueAt = todo.dueAt?.takeIf { it.isNotBlank() }
    if (dueAt != null) {
        val parsed = runCatching { Instant.parse(dueAt).atZone(zone) }.getOrNull()
        if (parsed != null) return parsed.toLocalDate() to parsed.toLocalTime()
    }
    val dueDate = todo.dueDate?.takeIf { it.isNotBlank() }
    if (dueDate != null) {
        val parsed = runCatching { LocalDate.parse(dueDate) }.getOrNull()
        if (parsed != null) return parsed to null
    }
    return null to null
}
