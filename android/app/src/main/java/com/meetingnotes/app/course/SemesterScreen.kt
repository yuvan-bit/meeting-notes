package com.meetingnotes.app.course

import android.util.AtomicFile
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.io.FileNotFoundException
import java.time.LocalDate
import java.time.ZoneId

private object SemesterFiles {
    @Synchronized
    fun load(file: AtomicFile): Semester? = try {
        file.openRead().use { Semester.read(it) }
    } catch (_: FileNotFoundException) {
        null
    }

    @Synchronized
    fun replace(file: AtomicFile, term: Semester?) {
        if (term == null) {
            file.delete()
        } else {
            val bytes = Json.encodeToString(term).encodeToByteArray()
            require(bytes.size <= 2 * 1024 * 1024)
            val stream = file.startWrite()
            try {
                stream.write(bytes)
                file.finishWrite(stream)
            } catch (failure: Exception) {
                file.failWrite(stream)
                throw failure
            }
        }
        check(load(file) == term)
    }
}

@Composable
internal fun SemesterScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val file = remember { AtomicFile(File(context.filesDir, "semester.json")) }
    val scope = rememberCoroutineScope()
    var saved by remember { mutableStateOf<Semester?>(null) }
    var preview by remember { mutableStateOf<Semester?>(null) }
    var previewSourceNote by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(true) }
    var clearing by remember { mutableStateOf(false) }
    var calendar by remember { mutableStateOf(false) }
    var academic by remember { mutableStateOf(false) }
    var academicPreview by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    val term = preview ?: saved
    val today = LocalDate.now(ZoneId.of("Asia/Shanghai"))
    var week by remember(term) { mutableIntStateOf(term?.weekAt(today) ?: 1) }

    LaunchedEffect(file) {
        withContext(Dispatchers.IO) { runCatching { SemesterFiles.load(file) } }
            .onSuccess { saved = it }
            .onFailure { error = "本机课表读取失败，请重新导入。" }
        busy = false
    }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            busy = true
            error = ""
            scope.launch {
                withContext(Dispatchers.IO) {
                    runCatching {
                        require(uri.scheme == "content")
                        requireNotNull(context.contentResolver.openInputStream(uri)).use { Semester.read(it) }
                    }
                }.onSuccess {
                    preview = it
                    previewSourceNote = ""
                    academicPreview = false
                }
                    .onFailure { error = "无法读取课表，请选择电脑端导出的完整 JSON 文件（不超过 2 MiB）。" }
                busy = false
            }
        }
    }
    fun replace(next: Semester?) {
        busy = true
        error = ""
        scope.launch {
            withContext(Dispatchers.IO) { runCatching { SemesterFiles.replace(file, next) } }
                .onSuccess {
                    saved = next
                    preview = null
                    previewSourceNote = ""
                    academicPreview = false
                }.onFailure { error = "无法更新本机课表，请检查存储空间后重试。" }
            busy = false
        }
    }
    if (academic || academicPreview) AcademicImportDialog(saved, academic, { academic = false }) { imported, note ->
        preview = imported
        previewSourceNote = note
        academicPreview = true
        academic = false
        error = ""
    }
    if (calendar) CalendarImport(saved, { calendar = false }) {
        preview = it
        previewSourceNote = ""
        academicPreview = false
        calendar = false
        error = ""
    }
    if (clearing) {
        AlertDialog(
            onDismissRequest = { clearing = false },
            title = { Text("清空本机整学期课表？") },
            text = { Text("原始文件、待办和系统日历将保留。") },
            confirmButton = { TextButton(onClick = { clearing = false; replace(null) }) { Text("清空") } },
            dismissButton = { TextButton(onClick = { clearing = false }) { Text("取消") } },
        )
    }
    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = onBack) { Text("返回") }
            Text(if (preview == null) "学期课表" else "课表预览 · 尚未导入", style = MaterialTheme.typography.titleLarge)
        }
        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        if (error.isNotBlank()) Text(error, color = MaterialTheme.colorScheme.error)
        if (preview == null) {
            Text("课表仅保存在本机，按北京时间显示，不会创建闹钟。",
                style = MaterialTheme.typography.bodySmall)
            Button(enabled = !busy, onClick = { academic = true }) { Text("导入教务课表") }
            OutlinedButton(enabled = !busy, onClick = { calendar = true }) { Text("从系统日历读取整学期") }
            Row(verticalAlignment = Alignment.CenterVertically) {
                TextButton(enabled = !busy, onClick = { picker.launch(arrayOf("*/*")) }) { Text("导入电脑端 JSON") }
                if (saved != null) TextButton(enabled = !busy, onClick = { clearing = true }) { Text("清空课表") }
            }
        } else {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Button(enabled = !busy, onClick = { preview?.let { replace(it) } }) {
                    Text(if (saved == null) "确认导入整学期" else "确认替换原课表")
                }
                }
            Row {
                if (academicPreview) TextButton(enabled = !busy, onClick = {
                    academic = true
                    preview = null
                    previewSourceNote = ""
                    academicPreview = false
                    error = ""
                }) { Text("返回修改") }
                TextButton(enabled = !busy, onClick = {
                    preview = null
                    previewSourceNote = ""
                    academicPreview = false
                    error = ""
                }) { Text("放弃预览") }
            }
        }
        if (term != null) {
            if (preview != null) {
                Text(remember(term) { term.previewNote() }, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                if (previewSourceNote.isNotBlank()) Text(previewSourceNote, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.tertiary)
            }
            Text("${term.monday} 开学 · 共 ${term.weeks} 周 · ${term.rows.size} 次课", style = MaterialTheme.typography.bodyMedium)
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                TextButton(enabled = week > 1, onClick = { week-- }) { Text("上周") }
                Text("第 $week 周", style = MaterialTheme.typography.titleMedium)
                TextButton(enabled = week < term.weeks, onClick = { week++ }) { Text("下周") }
            }
            key(term, week) {
                val days = remember { term.rows.filter { it.week == week }.groupBy { it.date } }
                LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp), contentPadding = PaddingValues(bottom = 16.dp)) {
                    if (days.isEmpty()) item { Text("本周没有课程") }
                    days.forEach { (date, lessons) ->
                        item {
                            val day = LocalDate.parse(date)
                            val weekday = "一二三四五六日"[day.dayOfWeek.value - 1]
                            Text("$date　周$weekday" + if (day == today) " · 今天" else "", color = MaterialTheme.colorScheme.primary)
                        }
                        items(lessons) { lesson ->
                            Card(Modifier.fillMaxWidth()) {
                                Column(Modifier.padding(14.dp)) {
                                    Text("${lesson.start}–${lesson.end}　${lesson.title}", style = MaterialTheme.typography.titleMedium)
                                    val place = listOf(lesson.location, lesson.teacher).filter { it.isNotBlank() }.joinToString(" · ")
                                    if (place.isNotEmpty()) Text(place, style = MaterialTheme.typography.bodyMedium)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
