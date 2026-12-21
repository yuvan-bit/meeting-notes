package com.meetingnotes.app.course

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import com.meetingnotes.app.data.LocalRecording
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Local-only picker. It never installs UTC trust or changes the original audio/timeline. */
@Composable
internal fun RecordingCourseAssociationDialog(
    recording: LocalRecording,
    semesterStore: SemesterLocalStore,
    store: RecordingCourseAssociationStore,
    onClose: () -> Unit,
    onSaved: (RecordingCourseAssociationView) -> Unit = {},
) {
    val scope = rememberCoroutineScope()
    var view by remember(recording.id) { mutableStateOf<RecordingCourseAssociationView?>(null) }
    var semesterView by remember(recording.id) { mutableStateOf<SemesterLocalView?>(null) }
    var match by remember(recording.id) { mutableStateOf<RecordingCourseMatch?>(null) }
    var selected by remember(recording.id) { mutableStateOf<Set<String>>(emptySet()) }
    var query by remember(recording.id) { mutableStateOf("") }
    var busy by remember(recording.id) { mutableStateOf(true) }
    var stopped by remember(recording.id) { mutableStateOf(false) }
    var error by remember(recording.id) { mutableStateOf("") }
    var confirmation by remember(recording.id) { mutableStateOf<String?>(null) }
    val current = view?.items?.firstOrNull { it.recordingId == recording.id }
    val snapshot = semesterView?.snapshot

    LaunchedEffect(recording.id, store, semesterStore) {
        try {
            val loaded = withContext(Dispatchers.IO) { store.load() to semesterStore.readCurrent() }
            if (loaded.first.ownerScope != loaded.second.ownerScope) throw RecordingCourseAssociationChangedException()
            view = loaded.first
            semesterView = loaded.second
            match = RecordingCourseAssociationEngine.match(recording.recordingTimeline, loaded.second.snapshot)
            val existing = loaded.first.items.firstOrNull { it.recordingId == recording.id }
            selected = existing?.courses?.map { it.lessonId }?.toSet() ?: emptySet()
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { error = "无法读取本机归类或课表，请关闭后重新核对。"; stopped = true }
        finally { busy = false }
    }

    fun commit(unlock: Boolean) {
        val captured = view ?: return
        val capturedSemester = semesterView ?: return
        val capturedSelection = selected.toSet()
        if (busy || stopped) return
        busy = true
        scope.launch {
            try {
                val saved = withContext(Dispatchers.IO) {
                    if (unlock) store.unlockConfirmed(captured, recording.id, confirmed = true)
                    else store.confirmManual(captured, recording.id, capturedSemester, capturedSelection, confirmed = true)
                }
                onSaved(saved)
                onClose()
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: Exception) {
                error = if (failure is RecordingCourseAssociationUnavailableException)
                    "保存结果无法确认，归类已停用；请重启应用后核对。"
                else "归类、课表或连接状态已变化，请关闭后重新核对；原资料已保留。"
                stopped = true
            } finally { busy = false }
        }
    }

    AlertDialog(
        onDismissRequest = { if (!busy) onClose() },
        properties = DialogProperties(dismissOnBackPress = !busy, dismissOnClickOutside = !busy),
        title = { Text("课程归类") },
        text = {
            Column(Modifier.heightIn(max = 560.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                Text(recording.title, style = MaterialTheme.typography.titleSmall)
                Text("${snapshot?.title ?: "尚无已确认课表"} · 仅保存本机", style = MaterialTheme.typography.bodySmall)
                current?.let { item ->
                    Text(if (item.locked) "人工归类已锁定，课表更新不会覆盖。" else "当前未锁定。",
                        style = MaterialTheme.typography.bodySmall)
                    if (item.courses.isEmpty() && item.locked) Text("已明确保留为未分类。", style = MaterialTheme.typography.bodySmall)
                    item.courses.forEach { ref ->
                        Text("已保存：${ref.date} ${ref.start.ifEmpty { "第${ref.periodStart}–${ref.periodEnd}节，钟点未知" }} ${ref.title}", style = MaterialTheme.typography.bodySmall)
                    }
                    if (item.courses.any { ref -> snapshot?.rowIds?.none { it.lessonId == ref.lessonId } != false })
                        Text("部分已保存课次不在当前课表中；历史归类仍保留。重新选择前请核对。", style = MaterialTheme.typography.bodySmall)
                }
                match?.let { result ->
                    Text(matchExplanation(result), style = MaterialTheme.typography.bodySmall)
                    if (result.candidates.isNotEmpty()) {
                        Text("按有效录音区间找到 ${result.candidates.size} 个候选；候选不会自动勾选。", style = MaterialTheme.typography.bodySmall)
                    }
                }
                HorizontalDivider()
                OutlinedTextField(
                    value = query, onValueChange = { if (it.length <= 200) query = it },
                    label = { Text("筛选课程或日期") }, singleLine = true, enabled = !busy && !stopped,
                    modifier = Modifier.fillMaxWidth(),
                )
                val rows = snapshot?.semester?.rows.orEmpty().withIndex().filter { (_, row) ->
                    query.isBlank() || row.title.contains(query, ignoreCase = true) || row.date.contains(query)
                }
                Text("已选 ${selected.size} 次课；不选课程并保存会锁定为未分类。", style = MaterialTheme.typography.bodySmall)
                TextButton(enabled = !busy && !stopped && selected.isNotEmpty(), onClick = { selected = emptySet() }) { Text("清空选择") }
                LazyColumn(Modifier.heightIn(max = 260.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                    itemsIndexed(rows, key = { _, indexed -> snapshot!!.rowIds[indexed.index].lessonId }) { _, indexed ->
                        val row = indexed.value
                        val id = snapshot!!.rowIds[indexed.index].lessonId
                        val candidate = match?.candidates?.any { it.course.lessonId == id } == true
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(checked = id in selected, enabled = !busy && !stopped, onCheckedChange = { checked ->
                                if (!checked || selected.size < 100) selected = if (checked) selected + id else selected - id
                            })
                            Column {
                                Text(row.title + if (candidate) " · 候选" else "", style = MaterialTheme.typography.bodyMedium)
                                Text("${row.date} ${if (row.hasClockTime) row.start + "–" + row.end else "第${row.periodStart}–${row.periodEnd}节，钟点未知"}",
                                    style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    }
                }
                if (error.isNotEmpty()) Text(error, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
            }
        },
        confirmButton = {
            TextButton(enabled = !busy && !stopped && view != null && semesterView != null &&
                selected.all { id -> snapshot?.rowIds?.any { it.lessonId == id } == true },
                onClick = { confirmation = "save" }) { Text("核对并锁定…") }
        },
        dismissButton = {
            Row {
                if (current?.locked == true) TextButton(enabled = !busy && !stopped,
                    onClick = { confirmation = "unlock" }) { Text("解除锁定…") }
                TextButton(enabled = !busy, onClick = onClose) { Text("关闭") }
            }
        },
    )

    confirmation?.let { action ->
        val unlock = action == "unlock"
        AlertDialog(
            onDismissRequest = { confirmation = null },
            title = { Text(if (unlock) "解除人工归类锁？" else "保存并锁定这些课程？") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (unlock) Text("解除后会移除当前手动课程关联，允许以后重新建议；原音频和课表会保留。")
                    else {
                        if (selected.isEmpty()) Text("此录音将明确保留为未分类，并锁定这一选择。")
                        snapshot?.rowIds?.forEachIndexed { index, ids ->
                            if (ids.lessonId in selected) {
                                val row = snapshot!!.semester.rows[index]
                                Text("${row.date} ${row.start.ifEmpty { "钟点未知" }} ${row.title}")
                            }
                        }
                        Text("手工确认会覆盖此录音已有归类。课表修订及以后生成的建议均不能覆盖锁定选择。")
                    }
                }
            },
            confirmButton = { TextButton(onClick = { confirmation = null; commit(unlock) }) { Text("确认") } },
            dismissButton = { TextButton(onClick = { confirmation = null }) { Text("返回核对") } },
        )
    }
}

private fun matchExplanation(result: RecordingCourseMatch): String = when (result.reason) {
    RecordingCourseMatchReason.MISSING_TIMELINE -> "旧录音没有可靠的开录轨迹，请手工选择课程。"
    RecordingCourseMatchReason.INVALID_TIMELINE -> "录音时间轨迹不能可靠解释，请手工核对课程。"
    RecordingCourseMatchReason.INCOMPLETE_TIMELINE -> "录音存在中断或未知终点，只显示已知有效区间的候选。"
    RecordingCourseMatchReason.MISSING_SEMESTER -> "请先在课表页确认并保存完整课表；也可明确保留未分类。"
    RecordingCourseMatchReason.INVALID_SEMESTER -> "课表时间或稳定身份无效，不能自动归类。"
    RecordingCourseMatchReason.UNVERIFIED_TIME -> "设备原始时间尚未验证为 UTC，候选仅供核对，不自动归类。"
    RecordingCourseMatchReason.UNKNOWN_LESSON_TIME -> "当天存在钟点未知的课次，请手工核对。"
    RecordingCourseMatchReason.MULTIPLE_LESSONS -> "有效区间涉及多次课或撞课，请手工选择。"
    RecordingCourseMatchReason.NO_MATCH -> "有效录音区间没有匹配课次，请手工核对。"
    RecordingCourseMatchReason.PARTIAL_COVERAGE -> "录音或时间不确定范围超出唯一课次，请手工核对。"
    RecordingCourseMatchReason.VERIFIED_UNIQUE -> "经验证的全部有效区间落在唯一课次内。"
}
