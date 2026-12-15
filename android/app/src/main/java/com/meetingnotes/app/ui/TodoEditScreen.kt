package com.meetingnotes.app.ui

import android.app.DatePickerDialog
import android.app.TimePickerDialog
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
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.meetingnotes.app.MeetingApp
import com.meetingnotes.app.data.TodoItem
import com.meetingnotes.app.data.TodoUpdateRequest
import com.meetingnotes.app.sync.TodoSyncScheduler
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId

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
        OutlinedButton(onClick = onDone) { Text("待办已不存在，返回列表") }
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
        val dueTime = if (useTime) time else null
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
                title = title,
                detail = detail,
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

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row {
            IconButton(onClick = onDone) {
                Icon(Icons.Filled.ArrowBack, contentDescription = "返回")
            }
            Text(
                if (existing == null) "新建待办" else "编辑待办",
                style = MaterialTheme.typography.titleLarge,
                modifier = Modifier.padding(top = 10.dp),
            )
        }
        OutlinedTextField(
            value = title,
            onValueChange = { title = it.take(200) },
            label = { Text("标题") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        OutlinedTextField(
            value = detail,
            onValueChange = { detail = it.take(1000) },
            label = { Text("详情") },
            minLines = 2,
            maxLines = 5,
            modifier = Modifier.fillMaxWidth(),
        )
        Text("优先级", style = MaterialTheme.typography.titleSmall)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf("high" to "高", "normal" to "普通", "low" to "低").forEach { (value, label) ->
                FilterChip(
                    selected = priority == value,
                    onClick = { priority = value },
                    label = { Text(label) },
                )
            }
        }
        Text("截止时间", style = MaterialTheme.typography.titleSmall)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { chooseDate() }) {
                Text(date?.toString() ?: "选择日期")
            }
            OutlinedButton(onClick = { chooseTime() }) {
                Text(time?.toString()?.take(5) ?: "选择时间")
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(
                selected = !useDate,
                onClick = { useDate = false; useTime = false },
                label = { Text("无日期") },
            )
            FilterChip(
                selected = useDate && !useTime,
                onClick = {
                    useDate = true
                    useTime = false
                    if (date == null) date = LocalDate.now()
                },
                label = { Text("全天") },
            )
            FilterChip(
                selected = useDate && useTime,
                onClick = { useDate = true; useTime = true; if (date == null) chooseDate() },
                label = { Text("具体时间") },
            )
        }
        Text(
            "模糊时间请保留在详情里；这里只记录确定的日期或时刻。",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Button(
            onClick = { save() },
            enabled = title.isNotBlank(),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text("保存")
        }
    }
}

private fun parseDue(todo: TodoItem?): Pair<LocalDate?, LocalTime?> {
    if (todo == null) return null to null
    val zone = ZoneId.systemDefault()
    val dueAt = todo.dueAt?.takeIf { it.isNotBlank() }
    if (dueAt != null) {
        val parsed = runCatching {
            Instant.parse(dueAt).atZone(zone)
        }.getOrNull()
        if (parsed != null) return parsed.toLocalDate() to parsed.toLocalTime()
    }
    val dueDate = todo.dueDate?.takeIf { it.isNotBlank() }
    if (dueDate != null) {
        val parsed = runCatching { LocalDate.parse(dueDate) }.getOrNull()
        if (parsed != null) return parsed to null
    }
    return null to null
}
