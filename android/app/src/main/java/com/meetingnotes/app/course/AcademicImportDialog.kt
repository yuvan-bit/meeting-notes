package com.meetingnotes.app.course

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private enum class AcademicSource(val label: String) {
    Portal("教务网页"), Screenshot("课表截图"), File("教务文件"), Text("粘贴课程列表"),
}

@Composable
internal fun AcademicImportDialog(
    saved: Semester?,
    shown: Boolean,
    onClose: () -> Unit,
    onPreview: (Semester, String) -> Unit,
) {
    val context = LocalContext.current
    val resolver = context.contentResolver
    val scope = rememberCoroutineScope()
    var first by remember { mutableStateOf(saved?.monday.orEmpty()) }
    var weeks by remember { mutableStateOf((saved?.weeks ?: 18).toString()) }
    var periods by remember { mutableStateOf("") }
    var table by remember { mutableStateOf("") }
    var sourceNote by remember { mutableStateOf("") }
    var source by remember { mutableStateOf<Uri?>(null) }
    var mode by remember { mutableStateOf<AcademicSource?>(null) }
    var showPeriods by remember { mutableStateOf(false) }
    var portal by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            source = uri
            mode = AcademicSource.File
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
                    showPeriods = true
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
        val slots = if (showPeriods) periods else ""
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
    if (portal) return AcademicPortalDialog(
        onClose = { portal = false },
        onTable = { csv, note ->
            table = csv
            source = null
            mode = AcademicSource.Portal
            sourceNote = note
            showPeriods = true
            portal = false
            error = ""
        },
    )
    AlertDialog(onDismissRequest = onClose, title = { Text("导入整学期课表") }, text = {
        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(enabled = !busy, onClick = { portal = true }, modifier = Modifier.fillMaxWidth()) {
                Text("企微扫码登录教务系统")
            }
            OutlinedButton(enabled = !busy, onClick = { screenshotPicker.launch(arrayOf("image/*")) }, modifier = Modifier.fillMaxWidth()) {
                Text("识别课表长截图")
            }
            if (busy && mode == null) Text("正在读取，请稍候。", style = MaterialTheme.typography.bodySmall)
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                TextButton(enabled = !busy, onClick = { picker.launch(arrayOf("*/*")) }) { Text("选择文件") }
                TextButton(enabled = !busy, onClick = {
                    if (mode != AcademicSource.Text) table = ""
                    mode = AcademicSource.Text
                    sourceNote = ""
                    source = null
                    error = ""
                }) { Text("粘贴课程列表") }
            }
            when (mode) {
                AcademicSource.File -> Text("已选择教务文件。支持 XLSX、CSV、TSV、TXT 和 ICS，最大 2 MiB。", style = MaterialTheme.typography.bodySmall)
                null -> Text("登录后查询整学期并切换到“列表”。也可选取同一页面的长截图，在手机上离线识别。",
                    style = MaterialTheme.typography.bodySmall)
                else -> {
                    Text("当前来源 · "+mode?.label, style = MaterialTheme.typography.bodySmall)
                    if (sourceNote.isNotBlank()) {
                        Text(sourceNote, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.tertiary)
                    }
                    OutlinedTextField(table, {
                        if (it.length <= 128 * 1024) { table = it; error = "" }
                        else { error = "文字太长，请改用文件导入。" }
                    }, label = { Text(if (mode == AcademicSource.Text) "粘贴带表头的课程明细" else "核对或修改识别结果") },
                        minLines = 3, maxLines = 8, enabled = !busy,
                        placeholder = { Text("课程,星期,周次,开始,结束,地点\n高数,周一,1-16,08:00,09:40,A101") })
                }
            }
            Text("按学校校历填写首个教学周的周一。只有节次的课表还需要填写学校作息。", style = MaterialTheme.typography.bodySmall)
            OutlinedTextField(first, { first = it.take(10); error = "" }, enabled = !busy, singleLine = true,
                label = { Text("首周周一") }, placeholder = { Text("2026-09-07") })
            OutlinedTextField(weeks, { weeks = it.take(2); error = "" }, enabled = !busy, singleLine = true, label = { Text("教学周数") })
            TextButton(enabled = !busy, onClick = { showPeriods = !showPeriods; error = "" }) { Text(if (showPeriods) "不使用学校作息" else "按节次填写学校作息") }
            if (showPeriods) OutlinedTextField(periods, { periods = it; error = "" }, enabled = !busy,
                label = { Text("从第 1 节起，每行一节") }, minLines = 2, maxLines = 6,
                placeholder = { Text("08:00-08:45\n08:55-09:40") })
        }
    }, confirmButton = {
        Column {
            if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            if (error.isNotBlank()) Text(error, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                TextButton(onClick = onClose) { Text("取消") }
                TextButton(enabled = !busy && (if (mode == AcademicSource.File) source != null else mode != null && table.isNotBlank()), onClick = { read() }) { Text("预览整学期") }
            }
        }
    })
}
