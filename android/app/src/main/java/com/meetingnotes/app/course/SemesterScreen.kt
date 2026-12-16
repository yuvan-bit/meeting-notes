package com.meetingnotes.app.course

import android.util.AtomicFile
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.background
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CalendarMonth
import androidx.compose.material.icons.filled.DeleteOutline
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
    var selectedDay by remember(term, today) {
        val monday = term?.let { LocalDate.parse(it.monday) }
        val insideTerm = monday != null && today >= monday && today < monday.plusWeeks(term.weeks.toLong())
        mutableIntStateOf(if (insideTerm) today.dayOfWeek.value - 1 else 0)
    }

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
    Column(
        Modifier.fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .padding(horizontal = 16.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
            }
            Column(Modifier.weight(1f)) {
                Text("学期课表", style = MaterialTheme.typography.titleLarge)
                Text(
                    if (term == null) {
                        "整学期安排 · 本机保存"
                    } else {
                        "${term.monday} 开学 · 共 ${term.weeks} 周 · " +
                            if (preview == null) "本机保存" else "尚未保存"
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                )
            }
        }
        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        if (error.isNotBlank()) {
            Surface(
                modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp),
                color = MaterialTheme.colorScheme.errorContainer,
                shape = RoundedCornerShape(14.dp),
            ) {
                Text(
                    error,
                    modifier = Modifier.padding(12.dp),
                    color = MaterialTheme.colorScheme.onErrorContainer,
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }

        if (term == null) {
            EmptySemesterState(
                enabled = !busy,
                onAcademic = { academic = true },
                onCalendar = { calendar = true },
                onFile = { picker.launch(arrayOf("*/*")) },
            )
        } else {
            if (preview == null) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    FilledTonalButton(
                        modifier = Modifier.weight(1.25f),
                        enabled = !busy,
                        onClick = { academic = true },
                    ) {
                        Icon(Icons.Filled.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("导入课表", maxLines = 1)
                    }
                    TextButton(
                        modifier = Modifier.weight(1f),
                        enabled = !busy,
                        onClick = { calendar = true },
                    ) { Text("系统日历", maxLines = 1) }
                    TextButton(
                        modifier = Modifier.weight(1f),
                        enabled = !busy,
                        onClick = { picker.launch(arrayOf("*/*")) },
                    ) { Text("JSON 文件", maxLines = 1) }
                    if (saved != null) {
                        IconButton(enabled = !busy, onClick = { clearing = true }) {
                            Icon(Icons.Filled.DeleteOutline, contentDescription = "清空课表")
                        }
                    }
                }
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        color = MaterialTheme.colorScheme.tertiaryContainer,
                        shape = RoundedCornerShape(16.dp),
                    ) {
                        Column(Modifier.padding(horizontal = 12.dp, vertical = 9.dp)) {
                            Text(
                                remember(term) { term.previewNote() },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onTertiaryContainer,
                            )
                            if (previewSourceNote.isNotBlank()) {
                                Text(
                                    previewSourceNote,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onTertiaryContainer,
                                )
                            }
                        }
                    }
                    Button(
                        modifier = Modifier.fillMaxWidth(),
                        enabled = !busy,
                        onClick = { preview?.let { replace(it) } },
                    ) {
                        Text(if (saved == null) "确认导入整学期" else "确认替换原课表")
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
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
            }
            SemesterWeekView(
                term = term,
                week = week,
                selectedDay = selectedDay,
                today = today,
                modifier = Modifier.weight(1f).padding(top = 8.dp, bottom = 8.dp),
                onWeekChange = { amount -> week = (week + amount).coerceIn(1, term.weeks) },
                onDayChange = { selectedDay = it },
            )
        }
    }
}

@Composable
private fun EmptySemesterState(
    enabled: Boolean,
    onAcademic: () -> Unit,
    onCalendar: () -> Unit,
    onFile: () -> Unit,
) {
    Column(
        modifier = Modifier.fillMaxSize().padding(bottom = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Surface(color = MaterialTheme.colorScheme.primaryContainer, shape = CircleShape) {
            Icon(
                Icons.Filled.CalendarMonth,
                contentDescription = null,
                modifier = Modifier.padding(20.dp).size(38.dp),
                tint = MaterialTheme.colorScheme.onPrimaryContainer,
            )
        }
        Spacer(Modifier.height(18.dp))
        Text("一张课表，安排一整个学期", style = MaterialTheme.typography.titleLarge)
        Spacer(Modifier.height(6.dp))
        Text(
            "从教务网页、课表截图或文件导入。\n确认前可以逐项检查和修改。",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(22.dp))
        FilledTonalButton(enabled = enabled, onClick = onAcademic) {
            Icon(Icons.Filled.Add, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text("导入教务课表")
        }
        TextButton(enabled = enabled, onClick = onCalendar) { Text("从系统日历读取") }
        TextButton(enabled = enabled, onClick = onFile) { Text("导入电脑端 JSON") }
        Spacer(Modifier.height(10.dp))
        Text(
            "仅保存在本机 · 不会创建闹钟",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}
