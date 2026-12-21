package com.meetingnotes.app.course

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.MoreHoriz
import androidx.compose.material.icons.filled.CalendarToday
import androidx.compose.material.icons.filled.CloudSync
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.NavigateBefore
import androidx.compose.material.icons.filled.NavigateNext
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.meetingnotes.app.ui.cutaway.CutawayCaption
import com.meetingnotes.app.ui.cutaway.CutawayRule
import com.meetingnotes.app.ui.cutaway.CutawayScheduleMark
import java.time.LocalDate

/** A weekly field sheet: a large issue number, day tabs, then a specimen-like time index. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun CutawaySemesterView(
    term: Semester?,
    preview: Semester?,
    previewNote: String,
    today: LocalDate,
    busy: Boolean,
    canSave: Boolean,
    error: String,
    onBack: (() -> Unit)?,
    onImportAcademic: () -> Unit,
    onImportCalendar: () -> Unit,
    onImportFile: () -> Unit,
    onCloud: () -> Unit,
    onPeriods: () -> Unit,
    onTermInfo: () -> Unit,
    onCreateCourse: () -> Unit,
    onExportWeek: (Int) -> Unit = {},
    onClear: () -> Unit,
    onSave: () -> Unit,
    replaceExisting: Boolean,
    canRevise: Boolean,
    onCancelPreview: () -> Unit,
    onRevise: () -> Unit,
    onRecognition: () -> Unit,
) {
    var week by rememberSaveable(term?.monday, term?.weeks, preview != null) {
        mutableIntStateOf(term?.weekAt(today) ?: 1)
    }
    var day by rememberSaveable(term?.monday, term?.weeks, preview != null) {
        mutableIntStateOf(if (term?.weekContaining(today) != null) today.dayOfWeek.value - 1 else 0)
    }
    var focused by remember { mutableStateOf<PeriodTimetableBlock?>(null) }
    var showManage by remember { mutableStateOf(false) }
    var showWeeks by remember { mutableStateOf(false) }
    val largeText = LocalDensity.current.fontScale >= 1.3f
    val compact = LocalConfiguration.current.screenWidthDp < 600 || largeText
    val days = remember(term, week) { term?.daysForWeek(week).orEmpty() }
    val grid = remember(term) { term?.let(::buildPeriodTimetable) }
    val selectedDay = days.getOrNull(day.coerceIn(0, 6))
    val blocks = selectedDay?.let { grid?.days?.get(it.date.toString()).orEmpty() }.orEmpty()
    val semester = term

    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            if (onBack != null) IconButton(onClick = onBack, enabled = !busy) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, "返回")
            }
            CutawayCaption("04 / 课表", Modifier.weight(1f))
            if (semester != null && preview == null) {
                IconButton(onClick = { onExportWeek(week) }, enabled = !busy) {
                    Icon(Icons.Filled.Share, "导出当周课表")
                }
                IconButton(onClick = onImportAcademic, enabled = canSave) {
                    Icon(Icons.Filled.Add, "导入课表")
                }
            }
            Box {
                IconButton(onClick = { showManage = true }, enabled = !busy) {
                    Icon(Icons.Filled.MoreHoriz, "课表管理与其他导入方式")
                }
                DropdownMenu(expanded = showManage, onDismissRequest = { showManage = false }) {
                    DropdownMenuItem(text = { Text("新建课程") },
                        leadingIcon = { Icon(Icons.Filled.Add, null) },
                        enabled = canSave && preview == null,
                        onClick = { showManage = false; onCreateCourse() })
                    HorizontalDivider()
                    DropdownMenuItem(text = { Text("跨设备课表") },
                        leadingIcon = { Icon(Icons.Filled.CloudSync, null) },
                        onClick = { showManage = false; onCloud() })
                    HorizontalDivider()
                    DropdownMenuItem(text = { Text("从系统日历导入") },
                        leadingIcon = { Icon(Icons.Filled.CalendarToday, null) },
                        onClick = { showManage = false; onImportCalendar() })
                    DropdownMenuItem(text = { Text("导入 JSON 课表") },
                        leadingIcon = { Icon(Icons.Filled.FolderOpen, null) },
                        onClick = { showManage = false; onImportFile() })
                    if (term != null) {
                        HorizontalDivider()
                        DropdownMenuItem(text = { Text("学校作息") }, enabled = canSave,
                            leadingIcon = { Icon(Icons.Filled.Schedule, null) },
                            onClick = { showManage = false; onPeriods() })
                        DropdownMenuItem(text = { Text("学期信息") }, enabled = !busy,
                            onClick = { showManage = false; onTermInfo() })
                        DropdownMenuItem(text = { Text("导出当周课表") }, enabled = !busy,
                            leadingIcon = { Icon(Icons.Filled.Share, null) },
                            onClick = { showManage = false; onExportWeek(week) })
                        DropdownMenuItem(text = { Text("清空本机课表", color = MaterialTheme.colorScheme.error) },
                            enabled = canSave,
                            leadingIcon = { Icon(Icons.Filled.DeleteOutline, null, tint = MaterialTheme.colorScheme.error) },
                            onClick = { showManage = false; onClear() })
                    }
                }
            }
        }
        CutawayRule(Modifier.padding(horizontal = 22.dp))

        if (semester == null) {
            EmptyCutawaySemester(
                busy = busy,
                onImportAcademic = onImportAcademic,
                onImportCalendar = onImportCalendar,
                onImportFile = onImportFile,
                onCreateCourse = onCreateCourse,
            )
        } else {
            Row(
                Modifier.fillMaxWidth().heightIn(min = 98.dp).padding(start = 23.dp, end = 12.dp, top = 6.dp, bottom = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Column(Modifier.clickable(role = Role.Button, onClick = { showWeeks = true })) {
                        Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(
                                "${week.toString().padStart(2, '0')}",
                                fontSize = if (largeText) 42.sp else 59.sp,
                                lineHeight = if (largeText) 48.sp else 62.sp,
                                fontWeight = FontWeight.Black,
                                fontFamily = FontFamily.SansSerif,
                                color = MaterialTheme.colorScheme.onBackground,
                            )
                            Column(Modifier.padding(bottom = if (largeText) 4.dp else 8.dp)) {
                                CutawayCaption("周次")
                                Text(
                                    "/ ${semester.weeks.toString().padStart(2, '0')}",
                                    style = MaterialTheme.typography.labelLarge,
                                    fontFamily = FontFamily.Monospace,
                                )
                            }
                        }
                        DropdownMenu(expanded = showWeeks, onDismissRequest = { showWeeks = false }) {
                            (1..semester.weeks).forEach { candidate ->
                                DropdownMenuItem(
                                    text = { Text("第 ${candidate.toString().padStart(2, '0')} 周") },
                                    onClick = { week = candidate; showWeeks = false },
                                )
                            }
                        }
                    }
                    Text(
                        "${semester.monday.replace('-', '.') }  —  ${semester.rows.size} 门课程",
                        style = MaterialTheme.typography.labelSmall,
                        fontFamily = FontFamily.Monospace,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Box(Modifier.size(if (compact) 70.dp else 100.dp).offset(x = if (compact) 6.dp else 4.dp)) {
                    CutawayScheduleMark(Modifier.fillMaxSize())
                }
            }

            preview?.let {
                if (compact) {
                    Column(
                        Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 5.dp),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Text("预览 · 未保存", Modifier.weight(1f), style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.primary)
                            if (previewNote.isNotBlank()) IconButton(onClick = onRecognition) {
                                Icon(Icons.Filled.Info, "识别说明")
                            }
                        }
                        FlowRow(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.End,
                            verticalArrangement = Arrangement.spacedBy(0.dp),
                        ) {
                            if (canRevise) TextButton(onClick = onRevise, enabled = canSave) { Text("修改") }
                            TextButton(onClick = onCancelPreview, enabled = !busy) { Text("放弃") }
                            Button(onClick = onSave, enabled = canSave) {
                                Text(if (replaceExisting) "替换" else "保存")
                            }
                        }
                    }
                } else {
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 22.dp, vertical = 5.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text("预览 · 未保存", Modifier.weight(1f), style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.primary)
                        if (previewNote.isNotBlank()) IconButton(onClick = onRecognition) {
                            Icon(Icons.Filled.Info, "识别说明")
                        }
                        if (canRevise) TextButton(onClick = onRevise, enabled = canSave) { Text("修改") }
                        TextButton(onClick = onCancelPreview, enabled = !busy) { Icon(Icons.Filled.Close, "放弃预览") }
                        Button(onClick = onSave, enabled = canSave) { Text(if (replaceExisting) "替换" else "保存") }
                    }
                }
                CutawayRule(Modifier.padding(horizontal = 22.dp))
            }
            if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            if (error.isNotBlank()) {
                Text(error, Modifier.fillMaxWidth().padding(horizontal = 22.dp, vertical = 7.dp),
                    color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
            }

            if (compact) {
                // Seven equal columns keep every day of the week visible at 320dp without a hidden horizontal scroll.
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 56.dp).selectableGroup()
                        .padding(horizontal = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    days.forEachIndexed { index, item ->
                        val chosen = index == day
                        Column(
                            Modifier.weight(1f).heightIn(min = 52.dp)
                                .selectable(selected = chosen, role = Role.Tab, onClick = { day = index })
                                .padding(vertical = 6.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(3.dp),
                        ) {
                            Text(
                                "周${weekdayName(item.date)}",
                                fontSize = 11.sp,
                                lineHeight = 14.sp,
                                maxLines = 1,
                                softWrap = false,
                                overflow = TextOverflow.Clip,
                                color = if (chosen) MaterialTheme.colorScheme.onBackground else MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Text(
                                item.date.dayOfMonth.toString(),
                                fontFamily = FontFamily.Monospace,
                                fontSize = 15.sp,
                                lineHeight = 18.sp,
                                fontWeight = if (chosen) FontWeight.Bold else FontWeight.Normal,
                                maxLines = 1,
                                softWrap = false,
                                color = if (chosen) MaterialTheme.colorScheme.onBackground else MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Box(Modifier.fillMaxWidth(.56f).height(if (chosen) 3.dp else 1.dp)
                                .background(if (chosen) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant))
                        }
                    }
                }
            } else {
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(horizontal = 15.dp).selectableGroup(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    IconButton(onClick = { week = (week - 1).coerceAtLeast(1) }, enabled = week > 1) {
                        Icon(Icons.Filled.NavigateBefore, "上一周")
                    }
                    Row(Modifier.weight(1f), horizontalArrangement = Arrangement.SpaceEvenly) {
                        days.forEachIndexed { index, item ->
                            val chosen = index == day
                            Column(
                                Modifier.weight(1f).selectable(
                                    selected = chosen,
                                    role = Role.Tab,
                                    onClick = { day = index },
                                )
                                    .padding(vertical = 9.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(2.dp),
                            ) {
                                Text("周${weekdayName(item.date)}", style = MaterialTheme.typography.labelSmall,
                                    color = if (chosen) MaterialTheme.colorScheme.onBackground else MaterialTheme.colorScheme.onSurfaceVariant)
                                Text(item.date.format(java.time.format.DateTimeFormatter.ofPattern("MM.dd")),
                                    style = MaterialTheme.typography.labelSmall, fontFamily = FontFamily.Monospace,
                                    fontWeight = if (chosen) FontWeight.Bold else FontWeight.Normal,
                                    color = if (chosen) MaterialTheme.colorScheme.onBackground else MaterialTheme.colorScheme.onSurfaceVariant)
                                Box(Modifier.fillMaxWidth(.48f).height(if (chosen) 3.dp else 1.dp)
                                    .background(if (chosen) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant))
                            }
                        }
                    }
                    IconButton(onClick = { week = (week + 1).coerceAtMost(semester.weeks) }, enabled = week < semester.weeks) {
                        Icon(Icons.Filled.NavigateNext, "下一周")
                    }
                }
            }
            Row(Modifier.fillMaxWidth().padding(start = 22.dp, end = 22.dp, top = 1.dp, bottom = 5.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Text(selectedDay?.date?.let { "${it.monthValue}月${it.dayOfMonth}日 周${weekdayName(it)}" } ?: "",
                    Modifier.weight(1f), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                CutawayCaption("${blocks.size.toString().padStart(2, '0')} 项")
            }
            CutawayRule(Modifier.padding(horizontal = 22.dp))
            if (blocks.isEmpty()) {
                Column(Modifier.fillMaxWidth().padding(top = 55.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    CutawayCaption("NO SIGNAL / 00")
                    Text("留白的一天", style = MaterialTheme.typography.headlineSmall, modifier = Modifier.padding(top = 12.dp))
                }
            } else {
                LazyColumn(Modifier.weight(1f).fillMaxWidth(), contentPadding = PaddingValues(bottom = 12.dp)) {
                    items(blocks) { block ->
                        val timing = if (block.hasClockTime) "${block.start} — ${block.end}"
                            else "${block.lessons.first().periodStart ?: block.startRow + 1}–${block.lessons.first().periodEnd ?: block.endRowExclusive} 节"
                        val startLabel = if (block.hasClockTime) block.start else "第$timing"
                        Column(
                            Modifier.fillMaxWidth().clickable(role = Role.Button, onClick = { focused = block })
                                .padding(horizontal = 22.dp, vertical = 12.dp),
                        ) {
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top,
                                horizontalArrangement = Arrangement.spacedBy(13.dp)) {
                                Column(Modifier.widthIn(min = 48.dp)) {
                                    Text(startLabel, style = MaterialTheme.typography.labelMedium,
                                        fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold)
                                    if (block.hasClockTime) Text(block.end, style = MaterialTheme.typography.labelSmall,
                                        fontFamily = FontFamily.Monospace, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                                Box(Modifier.padding(top = 2.dp).width(4.dp).heightIn(min = 39.dp)
                                    .background(MaterialTheme.colorScheme.primary))
                                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                    Text(block.title, style = MaterialTheme.typography.titleMedium,
                                        fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                    val metadata = listOfNotNull(block.location.takeIf(String::isNotBlank),
                                        block.teacher.takeIf(String::isNotBlank)).joinToString("  ·  ")
                                    if (metadata.isNotBlank()) Text(metadata, style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                    if (block.conflictCount > 0) Text("时段冲突 · ${block.conflictCount + 1} 门",
                                        style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error)
                                }
                                Icon(Icons.AutoMirrored.Filled.ArrowForward, "课程详情", Modifier.size(17.dp),
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            CutawayRule(Modifier.padding(top = 11.dp))
                        }
                    }
                }
            }
        }
    }

    focused?.let { block ->
        AlertDialog(
            onDismissRequest = { focused = null },
            title = { Text(block.title) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    val date = LocalDate.parse(block.date)
                    Text(date.format(java.time.format.DateTimeFormatter.ofPattern("M月d日 EEEE")))
                    Text(if (block.hasClockTime) "${block.start}–${block.end}" else "第 ${block.lessons.first().periodStart ?: block.startRow + 1}–${block.lessons.first().periodEnd ?: block.endRowExclusive} 节")
                    Text(block.location.ifBlank { "暂未提供上课地点" })
                    Text(block.teacher.ifBlank { "暂未提供授课教师" })
                    Text("第 ${block.lessons.first().week} 周")
                    if (block.conflictCount > 0) Text("同一时段还有其他课程。")
                }
            },
            confirmButton = { TextButton(onClick = { focused = null }) { Text("关闭") } },
        )
    }
}

@Composable
private fun EmptyCutawaySemester(
    busy: Boolean,
    onImportAcademic: () -> Unit,
    onImportCalendar: () -> Unit,
    onImportFile: () -> Unit,
    onCreateCourse: () -> Unit,
) {
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 23.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Box(Modifier.fillMaxWidth().height(170.dp)) {
            CutawayScheduleMark(Modifier.fillMaxSize(), variant = 1)
            Column(Modifier.align(Alignment.BottomStart)) {
                Text("学期", style = MaterialTheme.typography.displayMedium, fontWeight = FontWeight.Black)
                CutawayCaption("UNMOUNTED / 00")
            }
        }
        CutawayRule()
        Button(onClick = onImportAcademic, enabled = !busy, modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp)) {
            Text("识别并导入课表")
        }
        OutlinedButton(onClick = onCreateCourse, enabled = !busy, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
            Icon(Icons.Filled.Add, null, Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text("手动创建课程")
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            OutlinedButton(onClick = onImportCalendar, enabled = !busy, modifier = Modifier.weight(1f)) { Text("系统日历") }
            OutlinedButton(onClick = onImportFile, enabled = !busy, modifier = Modifier.weight(1f)) { Text("JSON 文件") }
        }
        Text("保存前可先预览。", style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
