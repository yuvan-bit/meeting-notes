package com.meetingnotes.app.ui

import com.meetingnotes.app.ui.theme.AdaptiveShape

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import com.meetingnotes.app.MeetingApp
import com.meetingnotes.app.course.LocalClassificationBridge
import com.meetingnotes.app.course.RecordingCourseAssociation
import com.meetingnotes.app.data.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun CloudClassificationDialog(recording: LocalRecording, onClose: () -> Unit, onOpenLocal: () -> Unit) {
    val context = LocalContext.current
    val container = (context.applicationContext as MeetingApp).container
    val transport = remember { OrganizationTransport(container.settings) }
    val scope = rememberCoroutineScope()
    var current by remember { mutableStateOf<RecordingClassification?>(null) }
    var local by remember { mutableStateOf<RecordingCourseAssociation?>(null) }
    var lessons by remember { mutableStateOf(emptyList<OrganizationLesson>()) }
    var selected by remember { mutableStateOf<Set<Pair<String, String>>>(emptySet()) }
    var kind by remember { mutableStateOf("unclassified") }
    var query by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf<String?>(null) }
    var confirmUnlock by remember { mutableStateOf(false) }
    var reload by remember { mutableIntStateOf(0) }

    LaunchedEffect(reload, recording.id) {
        busy = true
        error = null
        try {
            local = withContext(Dispatchers.IO) { container.recordingCourseAssociations.load().items.firstOrNull { it.recordingId == recording.id } }
            val id = requireNotNull(recording.serverRecordingId) { "录音尚未上传" }
            current = transport.classification(id)
            lessons = transport.lessons()
            if (local?.locked == true) {
                try {
                    current = LocalClassificationBridge(container.recordingCourseAssociations, transport).publishLock(recording.id, id) ?: current
                } catch (cancelled: CancellationException) { throw cancelled }
                catch (failure: Exception) { error = failure.message ?: "本机人工锁尚未同步，原选择仍保留" }
            }
            kind = current?.kind ?: "unclassified"
            selected = current?.courses?.map { it.semesterId to it.lessonId }?.toSet().orEmpty()
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (failure: Exception) { error = failure.message ?: "云端归类暂时无法读取" }
        finally { busy = false }
    }

    fun save(unlock: Boolean) {
        val captured = current ?: return
        if (local?.locked == true || busy) return
        val chosen = if (unlock || kind != "course") emptyList() else lessons.filter { (it.semesterId to it.lessonId) in selected }
        busy = true
        error = null
        scope.launch {
            try {
                // Re-read a local lock immediately before the CAS request. Cloud results
                // never write through to, or clear, the local association store.
                val latest = withContext(Dispatchers.IO) { container.recordingCourseAssociations.load().items.firstOrNull { it.recordingId == recording.id } }
                check(latest?.locked != true) { "本机已出现人工锁，请刷新后核对" }
                current = transport.classify(captured, if (unlock) "unclassified" else kind, !unlock, chosen)
                if (unlock) { kind = "unclassified"; selected = emptySet() }
                else onClose()
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: Exception) { error = failure.message ?: "归类未能同步，当前选择仍保留" }
            finally { busy = false }
        }
    }

    AlertDialog(
        onDismissRequest = { if (!busy) onClose() },
        properties = DialogProperties(dismissOnBackPress = !busy, dismissOnClickOutside = !busy),
        title = { Text("云端分类与课程") },
        text = { Column(Modifier.heightIn(max = 600.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            Text(recording.title, style = MaterialTheme.typography.titleSmall)
            current?.let { value ->
                Surface(color = MaterialTheme.colorScheme.surfaceVariant, shape = AdaptiveShape(RoundedCornerShape(16.dp))) {
                    Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                        Text("${classificationKind(value.kind)} · ${if (value.locked) "人工锁定" else "自动判断"}", style = MaterialTheme.typography.titleSmall)
                        Text(classificationReason(value.evidence["reason"]?.jsonPrimitive?.contentOrNull), style = MaterialTheme.typography.bodySmall)
                        value.evidence["content_excerpt"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }?.let { Text("原文依据：$it", style = MaterialTheme.typography.bodySmall) }
                        value.courses.forEach { Text("已关联：${it.date} ${it.title}", style = MaterialTheme.typography.bodySmall) }
                    }
                }
            }
            if (local?.locked == true) {
                Surface(color = MaterialTheme.colorScheme.primaryContainer, shape = AdaptiveShape(RoundedCornerShape(16.dp))) {
                    Text("本机有人工归类锁，云端自动结果不会覆盖本机选择。需要更改时，请先打开本机归类明确解除锁，再回来核对。",
                        modifier = Modifier.fillMaxWidth().padding(14.dp), style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onPrimaryContainer)
                }
                TextButton(onClick = onOpenLocal, enabled = !busy) { Text("查看本机归类锁") }
            }
            HorizontalDivider()
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(5.dp),
                verticalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                listOf("meeting", "course", "unclassified").forEach { value ->
                    FilterChip(selected = kind == value, onClick = { kind = value }, enabled = !busy && local?.locked != true, label = { Text(classificationKind(value)) })
                }
            }
            if (kind == "course") {
                Text("选择已发布课表中的课次；可选多个，保存后人工锁定。", style = MaterialTheme.typography.bodySmall)
                OutlinedTextField(query, { query = it.take(200) }, label = { Text("搜索课程或日期") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                if (lessons.isEmpty()) Text("尚无已发布课次，请先在课表中确认并发布。", style = MaterialTheme.typography.bodySmall)
                LazyColumn(Modifier.heightIn(max = 220.dp)) {
                    items(lessons.filter { query.isBlank() || it.title.contains(query, true) || it.date.contains(query) }, key = { it.semesterId + ":" + it.lessonId }) { lesson ->
                        val id = lesson.semesterId to lesson.lessonId
                        val checked = id in selected
                        val enabled = !busy && local?.locked != true
                        Row(
                            modifier = Modifier.fillMaxWidth().toggleable(
                                value = checked,
                                enabled = enabled,
                                role = Role.Checkbox,
                                onValueChange = { next ->
                                    if (!next || selected.size < 100) selected = if (next) selected + id else selected - id
                                },
                            ),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Checkbox(checked = checked, enabled = enabled, onCheckedChange = null)
                            Text("${lesson.date} ${lesson.title}", style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            }
            error?.let {
                Surface(color = MaterialTheme.colorScheme.errorContainer, shape = AdaptiveShape(RoundedCornerShape(14.dp))) {
                    Text(it, modifier = Modifier.fillMaxWidth().padding(12.dp), style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onErrorContainer)
                }
            }
            TextButton(onClick = { reload++ }, enabled = !busy) { Text("重新同步") }
        } },
        confirmButton = { TextButton(onClick = { save(false) }, enabled = !busy && current != null && local?.locked != true && (kind != "course" || selected.isNotEmpty() && selected.all { id -> lessons.any { it.semesterId == id.first && it.lessonId == id.second } })) { Text("保存并锁定") } },
        dismissButton = { Row {
            if (current?.locked == true && local?.locked != true) TextButton(onClick = { confirmUnlock = true }, enabled = !busy) { Text("解除云端锁") }
            TextButton(onClick = onClose, enabled = !busy) { Text("关闭") }
        } },
    )
    if (confirmUnlock) AlertDialog(
        onDismissRequest = { confirmUnlock = false }, title = { Text("解除云端人工归类？") },
        text = { Text("将云端归类设为未分类并解除人工锁。后续内容分析可再次自动分类，原录音与课表仍保留。") },
        confirmButton = { TextButton(onClick = { confirmUnlock = false; save(true) }) { Text("解除锁定") } },
        dismissButton = { TextButton(onClick = { confirmUnlock = false }) { Text("返回") } },
    )
}

private fun classificationKind(kind: String): String = when (kind) { "meeting" -> "会议"; "course" -> "课程"; else -> "未分类" }
private fun classificationReason(reason: String?): String = when (reason) {
    "manual" -> "人工更正优先，后续自动分析不会覆盖。"
    "unlocked" -> "已解除人工锁，等待后续内容分析。"
    "explicit_meeting_content" -> "原文明确属于会议，已优先归入独立会议分类。"
    "unique_lesson_and_classroom_content" -> "课堂内容与可信录音区间共同匹配到唯一课次。"
    "content_unknown" -> "原文缺少可靠的会议或课堂依据，暂保留未分类。"
    "no_unique_lesson" -> "录音区间未能唯一对应已发布课次。"
    "partial_coverage_or_content_conflict" -> "录音跨课、覆盖不足或内容冲突，需要手动核对。"
    "not_analyzed" -> "尚未取得可用的内容分析结果。"
    else -> "时间或内容证据尚不足，保留未分类并可手动更正。"
}
