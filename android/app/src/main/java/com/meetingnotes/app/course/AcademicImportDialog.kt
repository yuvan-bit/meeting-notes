package com.meetingnotes.app.course

import com.meetingnotes.app.ui.theme.AdaptiveShape

import android.app.DatePickerDialog
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.CalendarMonth
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.QrCodeScanner
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.meetingnotes.app.BuildConfig
import com.meetingnotes.app.ui.rememberDialogWindowInsets
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.ZoneId

private enum class AcademicSource(val label: String) {
    Portal("教务网页"), Screenshot("教务列表截图"), File("教务文件"), Text("粘贴课程列表"),
}

@Composable
internal fun AcademicImportDialog(
    saved: Semester?,
    shown: Boolean,
    onClose: () -> Unit,
    previewResult: Boolean = false,
    onPreview: (Semester, String) -> Unit,
) {
    val context = LocalContext.current
    val configuration = LocalConfiguration.current
    val stackFileChoices = configuration.screenWidthDp < 390 || configuration.fontScale >= 1.4f
    val resolver = context.contentResolver
    val scope = rememberCoroutineScope()
    val sampleResult = BuildConfig.COURSE_UI_PREVIEW && previewResult
    var first by remember { mutableStateOf(saved?.monday.orEmpty().ifEmpty { if (sampleResult) "2026-12-14" else "" }) }
    var weeks by remember { mutableStateOf((saved?.weeks ?: 18).toString()) }
    var periods by remember { mutableStateOf(saved?.periods?.joinToString("\n") { "${it.start}-${it.end}" }.orEmpty()) }
    var table by remember { mutableStateOf(if (sampleResult) "课程,星期,周次,节次,地点,教师\n交互设计基础,一,1-18,1-2,设计楼302,林老师\n视觉叙事,三,1-18,5-6,艺术楼201,陈老师" else "") }
    var sourceNote by remember { mutableStateOf(if (sampleResult) "已识别 2 条合成课程，请核对。" else "") }
    var source by remember { mutableStateOf<Uri?>(null) }
    var mode by remember { mutableStateOf<AcademicSource?>(if (sampleResult) AcademicSource.Portal else null) }
    var choosingSource by remember { mutableStateOf(!sampleResult) }
    var editingResult by remember { mutableStateOf(false) }
    var showPeriods by remember { mutableStateOf(false) }
    var portal by remember { mutableStateOf(false) }
    var chooser by remember { mutableStateOf(false) }
    var webSchool by remember { mutableStateOf<AcademicSchool?>(null) }
    var error by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            source = uri
            mode = AcademicSource.File
            choosingSource = false
            sourceNote = ""
            error = ""
        }
    }
    val screenshotPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            busy = true
            error = ""
            scope.launch {
                try {
                    val parsed = withContext(Dispatchers.IO) { recognizeAcademicScreenshot(context, uri) }
                    table = parsed.csv
                    sourceNote = listOf("已识别 ${parsed.csv.lineSequence().drop(1).count { it.isNotBlank() }} 条课程，请核对下方内容。")
                        .plus(parsed.warnings).joinToString("\n")
                    source = null
                    mode = AcademicSource.Screenshot
                    choosingSource = false
                    editingResult = false
                    showPeriods = false
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    val hint = e.message.orEmpty()
                    error = hint.takeIf { it.length <= 160 && it.any { ch -> ch in '一'..'鿿' } }
                        ?: "截图识别失败，请裁剪到课表列表区域后重试。"
                } finally {
                    busy = false
                }
            }
        }
    }
    fun read() {
        val selected = if (mode == AcademicSource.File) source else null
        val pasted = table
        val start = first
        val count = weeks
        val slots = periods
        busy = true
        error = ""
        scope.launch {
            try {
                val parsed = withContext(Dispatchers.IO) {
                    val bytes = if (selected == null) pasted.encodeToByteArray() else {
                        require(selected.scheme == "content") { "请从文件选择器中选择课表。" }
                        resolver.openInputStream(selected)?.use { Semester.readBytes(it) }
                            ?: throw java.io.IOException()
                    }
                    importAcademic(bytes, start, count, slots)
                }
                onPreview(parsed, sourceNote)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val hint = (e as? IllegalArgumentException)?.message.orEmpty()
                error = hint.takeIf { it.length <= 150 && it.any { ch -> ch in '一'..'鿿' } }
                    ?: "无法读取课表，请将文件保存到本机，或改为粘贴课程明细。"
                if (error.contains("作息")) showPeriods = true
            } finally { busy = false }
        }
    }
    if (!shown) return
    if (chooser) return AcademicPortalChooserDialog(
        onClose = { chooser = false },
        onOpenLegacy = {
            chooser = false
            portal = true
        },
        onOpenSchool = { school ->
            chooser = false
            webSchool = school
        },
    )
    val selectedWebSchool = webSchool
    if (selectedWebSchool != null) return AcademicWebPortalDialog(
        school = selectedWebSchool,
        onClose = {
            webSchool = null
            chooser = true
        },
        onTable = { csv, note ->
            table = csv
            source = null
            mode = AcademicSource.Portal
            choosingSource = false
            editingResult = false
            sourceNote = note
            showPeriods = false
            webSchool = null
            error = ""
        },
        onUseScreenshot = {
            chooser = false
            screenshotPicker.launch(arrayOf("image/*"))
        },
    )
    if (portal) return AcademicPortalDialog(
        onClose = { portal = false },
        onTable = { csv, note ->
            table = csv
            source = null
            mode = AcademicSource.Portal
            choosingSource = false
            editingResult = false
            sourceNote = note
            showPeriods = false
            portal = false
            error = ""
        },
    )
    val colors = MaterialTheme.colorScheme
    val selecting = choosingSource || mode == null
    fun chooseFirstMonday() {
        val current = runCatching { LocalDate.parse(first) }.getOrNull()
            ?: LocalDate.now(ZoneId.of("Asia/Shanghai"))
        DatePickerDialog(context, { _, year, month, day ->
            val date = LocalDate.of(year, month + 1, day)
            first = date.toString()
            error = if (date.dayOfWeek == DayOfWeek.MONDAY) "" else "请选择首个教学周的周一。"
        }, current.year, current.monthValue - 1, current.dayOfMonth).apply {
            setTitle("首个教学周的周一")
        }.show()
    }
    fun choosePastedList() {
        if (mode != AcademicSource.Text) table = ""
        mode = AcademicSource.Text
        sourceNote = ""
        source = null
        error = ""
        choosingSource = false
        editingResult = true
    }
    Dialog(
        onDismissRequest = { if (!selecting && !busy) choosingSource = true else onClose() },
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        val windowInsets = rememberDialogWindowInsets()
        Surface(
            modifier = Modifier.widthIn(max = 720.dp).fillMaxWidth(0.96f).fillMaxHeight(0.96f),
            shape = AdaptiveShape(RoundedCornerShape(24.dp)),
            color = colors.background,
        ) {
            Column(Modifier.fillMaxSize().padding(windowInsets.asPaddingValues())) {
                Row(
                    Modifier.fillMaxWidth().padding(start = 8.dp, end = 12.dp, top = 4.dp, bottom = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    IconButton(onClick = { if (selecting) onClose() else choosingSource = true }, enabled = !busy) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = if (selecting) "返回课表" else "更换导入方式")
                    }
                    Column(Modifier.weight(1f)) {
                        Text("导入课表", style = MaterialTheme.typography.titleLarge)
                        Text(
                            if (selecting) "选择来源" else "核对学期设置",
                            style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant,
                        )
                    }
                    if (!selecting) Button(
                        enabled = !busy && (if (mode == AcademicSource.File) source != null else table.isNotBlank()),
                        onClick = ::read,
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) { Text(if (busy) "整理中…" else "预览课表") }
                }
                if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                if (error.isNotBlank()) Surface(
                    color = colors.errorContainer, shape = AdaptiveShape(RoundedCornerShape(12.dp)),
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
                ) {
                    Text(error, Modifier.fillMaxWidth().padding(12.dp), color = colors.onErrorContainer, style = MaterialTheme.typography.bodySmall)
                }
                Column(
                    Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(18.dp),
                ) {
                    if (selecting) {
                        if (mode != null) TextButton(enabled = !busy, onClick = { choosingSource = false }) {
                            Text("继续整理当前${mode?.label.orEmpty()}")
                            Spacer(Modifier.width(6.dp))
                            Icon(Icons.AutoMirrored.Filled.ArrowForward, null, Modifier.size(16.dp))
                        }
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text("这一学期，\n一目了然。", style = MaterialTheme.typography.headlineLarge, color = colors.primary)
                            Text("从教务系统、列表截图或文件开始，把课程整理成可查看的周课表。",
                                style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
                        }
                        ImportSourceCard(
                            title = "连接学校教务", detail = "选择已适配学校，或输入其他学校教务网址",
                            icon = Icons.Filled.QrCodeScanner, emphasized = true, enabled = !busy,
                            onClick = { chooser = true },
                        )
                        ImportSourceCard(
                            title = "识别教务列表截图", detail = if (busy) "正在本机识别，请稍候…" else "含星期、节次与课程信息的列表长截图",
                            icon = Icons.Filled.Image, enabled = !busy,
                            onClick = { screenshotPicker.launch(arrayOf("image/*")) },
                        )
                        if (stackFileChoices) {
                            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                ImportSourceCard(
                                    title = "导入文件", detail = "XLSX · CSV · ICS 等", icon = Icons.Filled.Description,
                                    enabled = !busy, compact = true,
                                    onClick = { picker.launch(arrayOf("*/*")) },
                                )
                                ImportSourceCard(
                                    title = "粘贴列表", detail = "直接整理课程明细", icon = Icons.Filled.ContentPaste,
                                    enabled = !busy, compact = true,
                                    onClick = ::choosePastedList,
                                )
                            }
                        } else {
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                ImportSourceCard(
                                    title = "导入文件", detail = "XLSX · CSV · ICS 等", icon = Icons.Filled.Description,
                                    enabled = !busy, modifier = Modifier.weight(1f), compact = true,
                                    onClick = { picker.launch(arrayOf("*/*")) },
                                )
                                ImportSourceCard(
                                    title = "粘贴列表", detail = "直接整理课程明细", icon = Icons.Filled.ContentPaste,
                                    enabled = !busy, modifier = Modifier.weight(1f), compact = true,
                                    onClick = ::choosePastedList,
                                )
                            }
                        }
                        Text("导入后先预览，确认后再保存到你的课表。",
                            style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                    } else {
                        Surface(color = colors.primaryContainer, shape = AdaptiveShape(RoundedCornerShape(20.dp))) {
                            Row(Modifier.fillMaxWidth().padding(16.dp), verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                Icon(Icons.Filled.CheckCircle, null, tint = colors.onPrimaryContainer)
                                Column(Modifier.weight(1f)) {
                                    Text(mode?.label.orEmpty(), style = MaterialTheme.typography.titleMedium, color = colors.onPrimaryContainer)
                                    Text(if (mode == AcademicSource.File) "已选择文件" else if (mode == AcademicSource.Text) "粘贴或输入课程明细" else "已取得识别结果",
                                        style = MaterialTheme.typography.bodySmall, color = colors.onPrimaryContainer)
                                }
                                TextButton(enabled = !busy, onClick = { choosingSource = true }) { Text("更换") }
                            }
                        }
                        if (sourceNote.isNotBlank()) Text(sourceNote, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                        if (mode == AcademicSource.File) {
                            Text("支持 XLSX、CSV、TSV、TXT 和 ICS，文件不超过 2 MiB。",
                                style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                        } else {
                            if (mode != AcademicSource.Text) Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                Text("识别内容", style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                                TextButton(enabled = !busy, onClick = { editingResult = !editingResult }) {
                                    Text(if (editingResult) "收起内容" else "核对与修改")
                                }
                            }
                            if (mode == AcademicSource.Text || editingResult) OutlinedTextField(
                                value = table, onValueChange = {
                                    if (it.length <= 128 * 1024) { table = it; error = "" }
                                    else error = "文字太长，请改用文件导入。"
                                },
                                modifier = Modifier.fillMaxWidth(),
                                label = { Text(if (mode == AcademicSource.Text) "带表头的课程明细" else "核对或修改识别结果") },
                                minLines = 4, maxLines = 8, enabled = !busy,
                                placeholder = { Text("课程,星期,周次,开始,结束,地点\n高数,周一,1-16,08:00,09:40,A101") },
                            )
                        }
                        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            Text("学期设置", style = MaterialTheme.typography.titleMedium)
                            Text("按学校校历填写，课程日期会据此展开。",
                                style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                            OutlinedTextField(
                                first, { first = it.take(10); error = "" }, modifier = Modifier.fillMaxWidth(),
                                enabled = !busy, singleLine = true, label = { Text("首周周一") },
                                placeholder = { Text("2026-09-07") },
                                trailingIcon = { IconButton(enabled = !busy, onClick = ::chooseFirstMonday) {
                                    Icon(Icons.Filled.CalendarMonth, contentDescription = "选择首周日期")
                                } },
                            )
                            OutlinedTextField(
                                weeks, { weeks = it.filter(Char::isDigit).take(2); error = "" },
                                modifier = Modifier.fillMaxWidth(), enabled = !busy, singleLine = true,
                                label = { Text("教学周数") }, suffix = { Text("周") },
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            )
                        }
                        Surface(color = colors.surface, shape = AdaptiveShape(RoundedCornerShape(18.dp)), border = BorderStroke(1.dp, colors.outlineVariant)) {
                            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                                ) {
                                    Column(Modifier.weight(1f)) {
                                        Text("作息自动适配", style = MaterialTheme.typography.titleSmall)
                                        Text("按识别到的节次和时间排课", style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                                    }
                                    TextButton(enabled = !busy, onClick = { showPeriods = !showPeriods; error = "" }) {
                                        Text(if (showPeriods) "收起" else "调整")
                                    }
                                }
                                Text(
                                    if (periods.isBlank()) "只有节次也能直接生成课表，具体钟点在识别到后显示。"
                                    else "已沿用本机保存的学校作息，可展开调整或清空。课程自带的时间优先显示。",
                                    style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant,
                                )
                                if (showPeriods) {
                                    OutlinedTextField(periods, { periods = it; error = "" }, modifier = Modifier.fillMaxWidth(), enabled = !busy,
                                        label = { Text("从第 1 节起，每行一节") }, minLines = 2, maxLines = 6,
                                        placeholder = { Text("08:00-08:45\n08:55-09:40") })
                                    Text("选填。留空时直接使用课程中的节次和时间。", style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ImportSourceCard(
    title: String,
    detail: String,
    icon: ImageVector,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    emphasized: Boolean = false,
    compact: Boolean = false,
) {
    val colors = MaterialTheme.colorScheme
    val background = when { emphasized -> colors.primary; compact -> colors.surface; else -> colors.secondaryContainer }
    val foreground = when { emphasized -> colors.onPrimary; compact -> colors.onSurface; else -> colors.onSecondaryContainer }
    Surface(
        onClick = onClick, enabled = enabled, modifier = modifier.fillMaxWidth(),
        color = background, contentColor = foreground, shape = AdaptiveShape(RoundedCornerShape(22.dp)),
        border = if (compact) BorderStroke(1.dp, colors.outlineVariant) else null,
    ) {
        if (compact) Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Icon(icon, null, Modifier.size(26.dp))
            Text(title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
            Text(detail, style = MaterialTheme.typography.bodySmall)
        } else Row(Modifier.padding(20.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            Icon(icon, null, Modifier.size(30.dp))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                Text(detail, style = MaterialTheme.typography.bodySmall)
            }
            Icon(Icons.AutoMirrored.Filled.ArrowForward, null, Modifier.size(20.dp))
        }
    }
}
