package com.meetingnotes.app.course

import com.meetingnotes.app.ui.theme.AdaptiveShape

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.background
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CalendarMonth
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.CloudSync
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.MoreHoriz
import androidx.compose.material.icons.filled.EventAvailable
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.meetingnotes.app.MeetingApp
import com.meetingnotes.app.ui.theme.LocalCutawayUi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.LocalDate
import java.time.ZoneId

@Composable
internal fun SemesterScreen(onBack: (() -> Unit)? = null) {
    val context = LocalContext.current
    val container = (context.applicationContext as MeetingApp).container
    val store = container.semesterLocalStore
    val scope = rememberCoroutineScope()
    var localView by remember { mutableStateOf<SemesterLocalView?>(null) }
    val saved = localView?.snapshot?.semester
    var preview by remember { mutableStateOf<Semester?>(null) }
    var previewSourceNote by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(true) }
    var writeReady by remember { mutableStateOf(false) }
    var clearing by remember { mutableStateOf(false) }
    var calendar by remember { mutableStateOf(false) }
    var academic by remember { mutableStateOf(false) }
    var academicPreview by remember { mutableStateOf(false) }
    var showMenu by remember { mutableStateOf(false) }
    var showCloud by remember { mutableStateOf(false) }
    var showTermInfo by remember { mutableStateOf(false) }
    var metadataView by remember { mutableStateOf<SemesterLocalView?>(null) }
    var editPeriods by remember { mutableStateOf(false) }
    var creatingCourse by remember { mutableStateOf(false) }
    var exportRequest by remember { mutableStateOf<TimetableExportRequest?>(null) }
    var showRecognitionNote by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    val canSave = !busy && writeReady && localView != null
    val term = preview ?: saved
    val displayTimezone = localView?.snapshot?.timezone ?: SemesterLocalStore.SCHOOL_TIMEZONE
    var today by remember(displayTimezone) { mutableStateOf(LocalDate.now(ZoneId.of(displayTimezone))) }
    LaunchedEffect(displayTimezone) {
        while (isActive) {
            today = LocalDate.now(ZoneId.of(displayTimezone))
            delay(60_000)
        }
    }
    val calendarState = rememberSaveableStateHolder()

    LaunchedEffect(store) {
        withContext(Dispatchers.IO) { runCatching { store.load() } }
            .onSuccess { localView = it; writeReady = true }
            .onFailure { error = "本机课表读取未完成，原资料已保留。请退出课表后重新进入。" }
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
        if (busy) return
        val expected = localView
        if (expected == null || !writeReady) {
            error = "本机课表尚未读取成功，原资料已保留。请退出课表后重新进入。"
            return
        }
        busy = true
        error = ""
        scope.launch {
            withContext(Dispatchers.IO) { runCatching {
                if (next == null) store.clearConfirmed(expected) else store.saveConfirmed(expected, next)
            } }
                .onSuccess {
                    localView = it
                    writeReady = true
                    preview = null
                    previewSourceNote = ""
                    academicPreview = false
                }.onFailure {
                    writeReady = false
                    error = when (it) {
                        is SemesterGenerationMismatchException, is SemesterOwnerMismatchException,
                        is SemesterLocalSessionChangedException -> "课表或连接状态已变化，预览和原资料已保留。请退出课表后重新进入。"
                        else -> "本机课表更新未完成，预览和原资料已保留。请检查存储空间后退出课表并重新进入。"
                    }
                }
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
    val cloudView = localView
    if (showCloud && cloudView != null) {
        SemesterCloudDialog(container, cloudView, onClose = { showCloud = false }, onLocalInvalidated = { notice ->
            writeReady = false
            error = notice
        }) { adopted ->
            localView = adopted
            preview = null
            previewSourceNote = ""
            academicPreview = false
            error = ""
        }
    }
    if (editPeriods && saved != null) {
        SchoolPeriodEditor(saved.periods, onClose = { editPeriods = false }) { slots ->
            replace(saved.copy(periods = slots))
            editPeriods = false
        }
    }
    exportRequest?.let { request ->
        TimetableExportDialog(
            request = request,
            today = today,
            onClose = { exportRequest = null },
        )
    }
    if (creatingCourse) {
        CourseCreateDialog(
            existing = saved,
            timezone = displayTimezone,
            onClose = { creatingCourse = false },
        ) { created ->
            creatingCourse = false
            replace(created)
        }
    }
    metadataView?.let { editing ->
        SemesterMetadataDialog(editing, store, onClose = { metadataView = null }, onSaved = {
            localView = it
            error = ""
        }, onUnavailable = {
            writeReady = false
            error = it
        })
    }
    if (clearing) {
        AlertDialog(
            onDismissRequest = { clearing = false },
            title = { Text("清空本机整学期课表？") },
            text = { Text("原始文件、待办和系统日历将保留。") },
            confirmButton = { TextButton(enabled = canSave, onClick = { clearing = false; replace(null) }) { Text("清空") } },
            dismissButton = { TextButton(onClick = { clearing = false }) { Text("取消") } },
        )
    }
    if (showTermInfo && term != null) {
        AlertDialog(
            onDismissRequest = { showTermInfo = false },
            icon = { Icon(Icons.Filled.CalendarMonth, contentDescription = null) },
            title = { Text("这一学期") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(localView?.snapshot?.title ?: SemesterLocalStore.DEFAULT_TITLE)
                    Text("首周周一  ${term.monday}")
                    Text("教学周数  ${term.weeks} 周")
                    Text("课程安排  ${term.rows.size} 次")
                    Text("学校时区  ${localView?.snapshot?.timezone ?: SemesterLocalStore.SCHOOL_TIMEZONE}")
                    Text("课表保存在本机，可重新导入替换。", style = MaterialTheme.typography.bodySmall)
                }
            },
            confirmButton = { TextButton(onClick = { showTermInfo = false }) { Text("知道了") } },
            dismissButton = {
                TextButton(enabled = canSave && preview == null, onClick = {
                    metadataView = localView
                    showTermInfo = false
                }) { Text("编辑名称与时区") }
            },
        )
    }
    if (showRecognitionNote && preview != null) {
        AlertDialog(
            onDismissRequest = { showRecognitionNote = false },
            title = { Text("识别与导入说明") },
            text = { Text(previewSourceNote, modifier = Modifier.verticalScroll(rememberScrollState())) },
            confirmButton = { TextButton(onClick = { showRecognitionNote = false }) { Text("知道了") } },
        )
    }
    if (LocalCutawayUi.current) {
        CutawaySemesterView(
            term = term,
            preview = preview,
            previewNote = previewSourceNote,
            today = today,
            busy = busy,
            canSave = canSave,
            error = error,
            onBack = onBack,
            onImportAcademic = { academic = true },
            onImportCalendar = { calendar = true },
            onImportFile = { picker.launch(arrayOf("*/*")) },
            onCloud = { showCloud = true },
            onPeriods = { if (saved != null) editPeriods = true },
            onTermInfo = { showTermInfo = true },
            onCreateCourse = { creatingCourse = true },
            onExportWeek = { week ->
                term?.let { active ->
                    exportRequest = TimetableExportRequest(
                        term = active,
                        week = week,
                        title = localView?.snapshot?.title ?: SemesterLocalStore.DEFAULT_TITLE,
                    )
                }
            },
            onClear = { clearing = true },
            onSave = { preview?.let(::replace) },
            replaceExisting = saved != null,
            canRevise = academicPreview,
            onCancelPreview = {
                preview = null
                previewSourceNote = ""
                academicPreview = false
                if (writeReady) error = ""
            },
            onRevise = {
                if (academicPreview) academic = true
                preview = null
                previewSourceNote = ""
                academicPreview = false
                error = ""
            },
            onRecognition = { showRecognitionNote = true },
        )
    } else {
    Column(
        Modifier.fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .padding(horizontal = 16.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().heightIn(min = 64.dp).padding(vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (onBack != null) IconButton(onClick = onBack) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
            }
            Column(Modifier.weight(1f)) {
                Text("课表", style = MaterialTheme.typography.headlineMedium)
                Text(
                    if (term == null) {
                        "一周有序，一学期从容"
                    } else {
                        "${term.monday.replace('-', '.')} 起 · ${term.weeks} 个教学周"
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (term != null && preview == null) {
                Button(
                    enabled = canSave,
                    onClick = { academic = true },
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
                ) {
                    Icon(Icons.Filled.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("导入")
                }
            }
            if (preview == null) Box {
                IconButton(enabled = canSave, onClick = { showMenu = true }) {
                    Icon(Icons.Filled.MoreHoriz, contentDescription = "课表管理与其他导入方式")
                }
                DropdownMenu(expanded = showMenu, onDismissRequest = { showMenu = false }) {
                    DropdownMenuItem(
                        text = { Text("新建课程") },
                        leadingIcon = { Icon(Icons.Filled.Add, contentDescription = null) },
                        enabled = canSave,
                        onClick = { showMenu = false; creatingCourse = true },
                    )
                    HorizontalDivider()
                    DropdownMenuItem(
                        text = { Text("跨设备课表") },
                        leadingIcon = { Icon(Icons.Filled.CloudSync, contentDescription = null) },
                        onClick = { showMenu = false; showCloud = true },
                    )
                    HorizontalDivider()
                    DropdownMenuItem(
                        text = { Text("从系统日历导入") },
                        leadingIcon = { Icon(Icons.Filled.EventAvailable, contentDescription = null) },
                        onClick = { showMenu = false; calendar = true },
                    )
                    DropdownMenuItem(
                        text = { Text("导入 JSON 课表") },
                        leadingIcon = { Icon(Icons.Filled.FolderOpen, contentDescription = null) },
                        onClick = { showMenu = false; picker.launch(arrayOf("*/*")) },
                    )
                    if (saved != null) {
                        HorizontalDivider()
                        DropdownMenuItem(
                            text = { Text("学校作息") },
                            enabled = canSave,
                            leadingIcon = { Icon(Icons.Filled.Schedule, contentDescription = null) },
                            onClick = { showMenu = false; editPeriods = true },
                        )
                        DropdownMenuItem(
                            text = { Text("学期信息") },
                            leadingIcon = { Icon(Icons.Filled.Info, contentDescription = null) },
                            onClick = { showMenu = false; showTermInfo = true },
                        )
                        DropdownMenuItem(
                            text = { Text("清空本机课表", color = MaterialTheme.colorScheme.error) },
                            enabled = canSave,
                            leadingIcon = {
                                Icon(Icons.Filled.DeleteOutline, contentDescription = null, tint = MaterialTheme.colorScheme.error)
                            },
                            onClick = { showMenu = false; clearing = true },
                        )
                    }
                }
            }
        }
        if (busy) {
            LinearProgressIndicator(Modifier.fillMaxWidth())
            Text(
                if (localView == null) "正在读取本机课表…" else "正在保存课表…",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(vertical = 8.dp).semantics { liveRegion = LiveRegionMode.Polite },
            )
        }
        if (error.isNotBlank()) {
            Surface(
                modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp),
                color = MaterialTheme.colorScheme.errorContainer,
                shape = AdaptiveShape(RoundedCornerShape(14.dp)),
            ) {
                Text(
                    error,
                    modifier = Modifier.padding(12.dp).semantics { liveRegion = LiveRegionMode.Polite },
                    color = MaterialTheme.colorScheme.onErrorContainer,
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }

        if (term == null) {
            if (!busy) EmptySemesterState(
                enabled = canSave,
                onAcademic = { academic = true },
                onCalendar = { calendar = true },
                onFile = { picker.launch(arrayOf("*/*")) },
                onCreateCourse = { creatingCourse = true },
            )
        } else {
            if (preview != null) {
                Surface(
                    modifier = Modifier.fillMaxWidth().padding(bottom = 6.dp),
                    color = MaterialTheme.colorScheme.tertiaryContainer,
                    contentColor = MaterialTheme.colorScheme.onTertiaryContainer,
                    shape = AdaptiveShape(RoundedCornerShape(18.dp)),
                ) {
                    Column(Modifier.padding(start = 14.dp, end = 8.dp, top = 6.dp, bottom = 8.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("导入预览 · 尚未保存", modifier = Modifier.weight(1f),
                                style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
                            IconButton(
                                enabled = !busy,
                                onClick = {
                                    preview = null
                                    previewSourceNote = ""
                                    academicPreview = false
                                    if (writeReady) error = ""
                                },
                                modifier = Modifier.size(48.dp),
                            ) { Icon(Icons.Filled.Close, contentDescription = "放弃导入预览", modifier = Modifier.size(18.dp)) }
                        }
                        Text(remember(term) { term.previewNote() }, style = MaterialTheme.typography.bodySmall)
                        Column(
                            modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Button(enabled = canSave, onClick = { preview?.let { replace(it) } },
                                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                                Text(if (saved == null) "保存课表" else "替换并保存")
                            }
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                if (academicPreview) TextButton(enabled = canSave, onClick = {
                                    academic = true
                                    preview = null
                                    previewSourceNote = ""
                                    academicPreview = false
                                    error = ""
                                }) { Text("返回修改") }
                                Spacer(Modifier.weight(1f))
                                if (previewSourceNote.isNotBlank()) TextButton(
                                    onClick = { showRecognitionNote = true },
                                ) {
                                    Icon(Icons.Filled.Info, contentDescription = null, modifier = Modifier.size(18.dp))
                                    Spacer(Modifier.width(6.dp))
                                    Text("识别说明")
                                }
                            }
                        }
                    }
                }
            }
            // Keep each term's position through tab changes and previews. Loading starts
            // with no term, so the saved position is restored only after its identity is known.
            calendarState.SaveableStateProvider("${term.monday}/${term.weeks}/$displayTimezone") {
                var week by rememberSaveable { mutableIntStateOf(term.weekAt(today)) }
                var selectedDay by rememberSaveable {
                    mutableIntStateOf(if (term.weekContaining(today) != null) today.dayOfWeek.value - 1 else 0)
                }
                SemesterWeekView(
                    term = term,
                    week = week,
                    selectedDay = selectedDay,
                    today = today,
                    modifier = Modifier.weight(1f).padding(bottom = 8.dp),
                    onWeekChange = { amount -> week = (week + amount).coerceIn(1, term.weeks) },
                    onDayChange = { selectedDay = it },
                    onExportWeek = { activeWeek ->
                        exportRequest = TimetableExportRequest(
                            term = term,
                            week = activeWeek,
                            title = localView?.snapshot?.title ?: SemesterLocalStore.DEFAULT_TITLE,
                        )
                    },
                    timezone = ZoneId.of(displayTimezone),
                )
            }
        }
    }
    }
}

@Composable
private fun EmptySemesterState(
    enabled: Boolean,
    onAcademic: () -> Unit,
    onCalendar: () -> Unit,
    onFile: () -> Unit,
    onCreateCourse: () -> Unit,
) {
    Column(
        modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 12.dp, vertical = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        EmptyTimetableIllustration(Modifier.fillMaxWidth().height(168.dp))
        Spacer(Modifier.height(28.dp))
        Text("这一学期\n从课表开始", style = MaterialTheme.typography.headlineLarge, textAlign = TextAlign.Center)
        Spacer(Modifier.height(14.dp))
        Text(
            "识别教务列表截图，或连接学校教务。\n按周查看课程，时间与地点一目了然。",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(28.dp))
        Button(enabled = enabled, onClick = onAcademic, modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp)) {
            Icon(Icons.Filled.Add, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text("识别并导入课表")
        }
        Spacer(Modifier.height(8.dp))
        OutlinedButton(enabled = enabled, onClick = onCreateCourse, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
            Icon(Icons.Filled.Add, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text("手动创建课程")
        }
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            TextButton(enabled = enabled, onClick = onCalendar) { Text("系统日历") }
            TextButton(enabled = enabled, onClick = onFile) { Text("JSON 文件") }
        }
        Spacer(Modifier.height(8.dp))
        Text(
            "识别后先预览，确认后保存在本机；也可直接手动创建课程",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun EmptyTimetableIllustration(modifier: Modifier = Modifier) {
    val paper = MaterialTheme.colorScheme.surface
    val rule = MaterialTheme.colorScheme.outlineVariant
    val green = MaterialTheme.colorScheme.primary
    val clay = MaterialTheme.colorScheme.secondary
    val purple = MaterialTheme.colorScheme.tertiary
    Canvas(modifier) {
        val boardWidth = size.width * 0.86f
        val boardLeft = (size.width - boardWidth) / 2f
        val top = 8.dp.toPx()
        val boardHeight = size.height - top * 2f
        drawRoundRect(paper, Offset(boardLeft, top), Size(boardWidth, boardHeight), CornerRadius(18.dp.toPx()))
        val inset = 16.dp.toPx()
        val colWidth = (boardWidth - inset * 2) / 5f
        val header = 26.dp.toPx()
        val row = (boardHeight - header - inset) / 3f
        for (column in 0..4) {
            val x = boardLeft + inset + colWidth * column
            drawRoundRect(rule, Offset(x + 7.dp.toPx(), top + 12.dp.toPx()), Size(colWidth - 14.dp.toPx(), 3.dp.toPx()), CornerRadius(2.dp.toPx()))
        }
        for (line in 0..3) {
            val y = top + header + row * line
            drawLine(rule.copy(alpha = 0.55f), Offset(boardLeft + inset, y), Offset(boardLeft + boardWidth - inset, y), 1.dp.toPx())
        }
        val blocks = listOf(Triple(0, 0, green), Triple(1, 1, clay), Triple(2, 0, purple), Triple(3, 2, green), Triple(4, 1, clay))
        blocks.forEach { (column, slot, color) ->
            val x = boardLeft + inset + colWidth * column + 3.dp.toPx()
            val y = top + header + row * slot + 4.dp.toPx()
            val width = colWidth - 6.dp.toPx()
            val height = row - 8.dp.toPx()
            drawRoundRect(color.copy(alpha = 0.16f), Offset(x, y), Size(width, height), CornerRadius(6.dp.toPx()))
            drawRoundRect(color, Offset(x + 6.dp.toPx(), y + 8.dp.toPx()), Size(width * 0.52f, 3.dp.toPx()), CornerRadius(2.dp.toPx()))
            drawRoundRect(color.copy(alpha = 0.45f), Offset(x + 6.dp.toPx(), y + 16.dp.toPx()), Size(width * 0.7f, 2.dp.toPx()), CornerRadius(2.dp.toPx()))
        }
    }
}
