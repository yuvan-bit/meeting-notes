package com.meetingnotes.app.course

import com.meetingnotes.app.ui.theme.AdaptiveShape
import com.meetingnotes.app.ui.rememberDialogWindowInsets

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.meetingnotes.app.AppContainer
import com.meetingnotes.app.data.SemesterPublicationHeader
import com.meetingnotes.app.data.SemesterPublicationPending
import com.meetingnotes.app.data.SemesterPublicationState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonPrimitive

private sealed interface SemesterCloudConfirmation {
    data class Publish(val view: SemesterLocalView) : SemesterCloudConfirmation
    data class Discard(val pending: SemesterPublicationPending) : SemesterCloudConfirmation
    data class Adopt(val candidate: SemesterPublicationCandidate) : SemesterCloudConfirmation
    data object Resume : SemesterCloudConfirmation
}

/** Opening reads the local queue; confirmed pending uploads may also resume in the background. */
@Composable
internal fun SemesterCloudDialog(
    container: AppContainer,
    displayedView: SemesterLocalView,
    onClose: () -> Unit,
    onLocalInvalidated: (String) -> Unit,
    onAdopted: (SemesterLocalView) -> Unit,
) {
    val scope = rememberCoroutineScope()
    var controller by remember { mutableStateOf<SemesterPublicationController?>(null) }
    var queue by remember { mutableStateOf<SemesterPublicationState?>(null) }
    var busy by remember { mutableStateOf(true) }
    var halted by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf("") }
    var headers by remember { mutableStateOf<List<SemesterPublicationHeader>>(emptyList()) }
    var loaded by remember { mutableStateOf(false) }
    var complete by remember { mutableStateOf(false) }
    var nextCursor by remember { mutableStateOf<String?>(null) }
    var usedCursors by remember { mutableStateOf<Set<String>>(emptySet()) }
    var candidate by remember { mutableStateOf<SemesterPublicationCandidate?>(null) }
    var confirmation by remember { mutableStateOf<SemesterCloudConfirmation?>(null) }
    val enabled = !busy && !halted && controller != null

    fun accept(result: SemesterPublicationControllerResult) {
        result.state?.let { queue = it }
        message = result.message
        if (result.status in setOf("session_changed", "local_changed", "storage_unavailable", "local_storage_unavailable")) {
            halted = true
            candidate = null
            onLocalInvalidated(result.message)
        }
        result.localView?.let { view -> candidate = null; onAdopted(view) }
    }

    fun request(
        action: suspend (SemesterPublicationController) -> SemesterPublicationControllerResult,
        received: (SemesterPublicationControllerResult) -> Unit = {},
    ) {
        if (busy || halted) return
        val current = controller ?: return
        busy = true
        scope.launch {
            try {
                val result = withContext(Dispatchers.IO) { action(current) }
                accept(result)
                received(result)
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                message = "无法确认操作是否已完成，请关闭并重新进入课表核对。"
                halted = true
                onLocalInvalidated(message)
            } finally { busy = false }
        }
    }

    fun loadPage(cursor: String?) {
        request({ it.list(cursor) }) { result ->
            val page = result.page ?: return@request
            val previous = if (cursor == null) emptyList() else headers
            val cursors = if (cursor == null) emptySet() else usedCursors + cursor
            if (page.items.any { row -> previous.any { it.semesterId == row.semesterId } } ||
                page.nextCursor != null && page.nextCursor in cursors) {
                message = "远端分页结果无法确认，请重新读取列表；本机课表已保留。"
                return@request
            }
            headers = previous + page.items
            usedCursors = cursors
            nextCursor = page.nextCursor
            complete = page.complete
            loaded = true
        }
    }

    fun readPreview(header: SemesterPublicationHeader) {
        candidate = null
        request({ it.preview(header) }) { result -> candidate = result.candidate }
    }

    LaunchedEffect(container) {
        try {
            val initialized = withContext(Dispatchers.IO) {
                container.semesterPublicationController().let { it to it.status() }
            }
            controller = initialized.first
            accept(initialized.second)
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            message = "无法读取发布队列或确认连接身份，请重启应用后核对；原资料已保留。"
            halted = true
            onLocalInvalidated(message)
        } finally { busy = false }
    }

    val shownCandidate = candidate
    Dialog(
        onDismissRequest = { if (!busy) onClose() },
        properties = DialogProperties(usePlatformDefaultWidth = false, dismissOnBackPress = !busy, dismissOnClickOutside = !busy),
    ) {
        val windowInsets = rememberDialogWindowInsets()
        Surface(
            modifier = Modifier.widthIn(max = 720.dp).fillMaxWidth(0.94f).fillMaxHeight(0.92f),
            shape = AdaptiveShape(RoundedCornerShape(24.dp)),
            color = MaterialTheme.colorScheme.surface,
        ) {
            Column(Modifier.fillMaxSize().padding(windowInsets.asPaddingValues()).padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text("跨设备课表", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
                    TextButton(enabled = !busy, onClick = onClose) { Text("关闭") }
                }
                if (busy) Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                    Text("正在处理…", style = MaterialTheme.typography.bodySmall)
                }
                if (message.isNotEmpty()) Surface(
                    modifier = Modifier.fillMaxWidth(),
                    color = if (halted) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.primaryContainer,
                    contentColor = if (halted) MaterialTheme.colorScheme.onErrorContainer else MaterialTheme.colorScheme.onPrimaryContainer,
                    shape = AdaptiveShape(RoundedCornerShape(14.dp)),
                ) {
                    Text(message,
                        modifier = Modifier.padding(12.dp).semantics { liveRegion = LiveRegionMode.Polite },
                        style = MaterialTheme.typography.bodySmall)
                }
                LazyColumn(Modifier.weight(1f).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    item {
                        Text("本机已保存的学期", style = MaterialTheme.typography.titleMedium)
                        displayedView.snapshot?.let { SemesterCloudSummary(it) }
                            ?: Text("本机尚无课表，可先查看远端学期。", style = MaterialTheme.typography.bodySmall)
                        TextButton(
                            enabled = enabled && queue != null && queue?.pending == null && displayedView.snapshot != null,
                            onClick = { confirmation = SemesterCloudConfirmation.Publish(displayedView) },
                        ) { Text("发布本机整学期…") }
                    }
                    item { HorizontalDivider() }
                    item {
                        Text("发布进度", style = MaterialTheme.typography.titleMedium)
                        val state = queue
                        val pending = state?.pending
                        if (state == null) Text("发布队列尚未读取成功。", style = MaterialTheme.typography.bodySmall)
                        else if (pending == null) Text(
                            if (state.lastSuccess == null) "暂无待发布学期。"
                            else "最近一次发布已完成 · 版本 ${state.lastSuccess.receipt.snapshot.revision}",
                            style = MaterialTheme.typography.bodySmall,
                        ) else {
                            val title = (pending.operation.semester["title"] as? JsonPrimitive)?.content ?: "待发布学期"
                            Text(title, fontWeight = FontWeight.Medium)
                            Text("${pending.operation.lessons.size} 次课 · 待发布的是确认时的完整内容", style = MaterialTheme.typography.bodySmall)
                            Text(when {
                                state.authenticationPaused -> "连接验证失效，发布已暂停。重新连接后，关闭并重开此窗口，再确认恢复。"
                                state.conflict != null -> "远端学期已变化。请预览远端版本，核对后决定采用或弃用本次请求。"
                                state.rejectedStatus != null -> "服务器未接受发布（${state.rejectedStatus}）。原请求已保留；404 表示服务器尚不支持或学期不可用。"
                                else -> "请求已保存，将在联网后继续发送当时确认的内容；关闭窗口或重启后仍会保留进度。"
                            }, style = MaterialTheme.typography.bodySmall)
                            state.conflict?.current?.let { head ->
                                TextButton(enabled = enabled, onClick = { readPreview(head) }) { Text("预览冲突的远端版本 ${head.revision}") }
                            }
                            if (state.authenticationPaused) TextButton(enabled = enabled, onClick = { confirmation = SemesterCloudConfirmation.Resume }) { Text("确认恢复发布…") }
                            else if (state.conflict == null && state.rejectedStatus == null) TextButton(enabled = enabled, onClick = { request({ it.retry() }) }) { Text("重试已确认的发布") }
                            TextButton(enabled = enabled, onClick = { confirmation = SemesterCloudConfirmation.Discard(pending) }) { Text("弃用此发布请求…") }
                        }
                        TextButton(enabled = enabled, onClick = { request({ it.status() }) }) { Text("刷新本机发布状态") }
                    }
                    item { HorizontalDivider() }
                    item {
                        Text("远端学期", style = MaterialTheme.typography.titleMedium)
                        Text("手动读取当前连接账号的学期，先预览，再确认替换本机课表。", style = MaterialTheme.typography.bodySmall)
                        OutlinedButton(enabled = enabled, onClick = { loadPage(null) }) { Text(if (loaded) "重新读取列表" else "读取远端学期") }
                    }
                    itemsIndexed(headers, key = { _, header -> header.semesterId }) { _, header ->
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(header.title, fontWeight = FontWeight.Medium)
                            Text("版本 ${header.revision} · ${header.lessonCount} 次课", style = MaterialTheme.typography.bodySmall)
                            TextButton(enabled = enabled, onClick = { readPreview(header) }) { Text("预览此版本") }
                        }
                    }
                    if (loaded) item {
                        Text(
                            if (complete && headers.isEmpty()) "此轮列表中没有已发布的学期。"
                            else if (complete) "此轮列表已读取完成，共 ${headers.size} 个学期。"
                            else "已读取 ${headers.size} 个学期，列表尚未完整。",
                            style = MaterialTheme.typography.bodySmall,
                        )
                        if (!complete) TextButton(enabled = enabled && nextCursor != null, onClick = { nextCursor?.let(::loadPage) }) { Text("加载更多学期") }
                    }
                    if (shownCandidate != null) {
                        item { HorizontalDivider() }
                        item {
                            Text("远端完整预览 · 版本 ${shownCandidate.publication.revision}", style = MaterialTheme.typography.titleMedium)
                            SemesterCloudSummary(shownCandidate.preview.snapshot)
                            Text("以下是该版本的完整课次。采用后将替换本机整学期，已有待发布请求会保留。", style = MaterialTheme.typography.bodySmall)
                            TextButton(enabled = enabled, onClick = { confirmation = SemesterCloudConfirmation.Adopt(shownCandidate) }) { Text("确认采用此完整学期…") }
                        }
                        itemsIndexed(shownCandidate.preview.snapshot.semester.rows) { index, lesson -> SemesterCloudLesson(index, lesson) }
                        item { Text("完整预览结束", style = MaterialTheme.typography.labelMedium) }
                    }
                }
            }
        }
    }

    confirmation?.let { decision ->
        AlertDialog(
            onDismissRequest = { confirmation = null },
            title = { Text(when (decision) {
                is SemesterCloudConfirmation.Publish -> "发布本机整学期？"
                is SemesterCloudConfirmation.Discard -> "弃用此发布请求？"
                is SemesterCloudConfirmation.Adopt -> "替换本机整学期？"
                SemesterCloudConfirmation.Resume -> "恢复已确认的发布？"
            }) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    when (decision) {
                        is SemesterCloudConfirmation.Publish -> {
                            decision.view.snapshot?.let { SemesterCloudSummary(it) }
                            Text("请核对时区与首周日期。确认后，将把本学期全部课程、课次、教师、地点和学校作息上传到当前配对服务器及账号，作为新的远端版本。")
                            Text("关闭窗口、重启或恢复联网后会继续发送本次确认的内容；遇到冲突或连接失效会暂停，供你核对。")
                        }
                        is SemesterCloudConfirmation.Discard -> Text("只弃用刚才显示的待发布内容。本机课表和远端版本会保留；请求可能已被服务器接收，可先读取远端列表核对。")
                        is SemesterCloudConfirmation.Adopt -> {
                            SemesterCloudSummary(decision.candidate.preview.snapshot)
                            Text("确认后，用刚才预览的远端版本替换本机完整课表。采用会保留远端课程身份，已有待发布请求仍会保留。")
                        }
                        SemesterCloudConfirmation.Resume -> Text("确认使用当前连接继续发送此前确认并保存的完整学期内容。请先完成连接验证；此次操作会实际重试上传。")
                    }
                }
            },
            confirmButton = {
                TextButton(enabled = enabled, onClick = {
                    confirmation = null
                    when (decision) {
                        is SemesterCloudConfirmation.Publish -> request({ it.publishConfirmed(decision.view, true) })
                        is SemesterCloudConfirmation.Discard -> request({ it.discardConfirmed(decision.pending, true) })
                        is SemesterCloudConfirmation.Adopt -> request({ it.adoptConfirmed(decision.candidate, true) })
                        SemesterCloudConfirmation.Resume -> request({ it.resumeAuthenticationConfirmed(true) })
                    }
                }) {
                    Text(when (decision) {
                        is SemesterCloudConfirmation.Publish -> "确认发布整学期"
                        is SemesterCloudConfirmation.Discard -> "弃用此请求"
                        is SemesterCloudConfirmation.Adopt -> "替换本机课表"
                        SemesterCloudConfirmation.Resume -> "恢复发布"
                    })
                }
            },
            dismissButton = { TextButton(onClick = { confirmation = null }) { Text("取消") } },
        )
    }
}

@Composable
private fun SemesterCloudSummary(snapshot: SemesterSnapshot) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(snapshot.title, fontWeight = FontWeight.Medium)
        Text("首周周一 ${snapshot.semester.monday} · ${snapshot.semester.weeks} 周", style = MaterialTheme.typography.bodySmall)
        Text("时区 ${snapshot.timezone} · ${snapshot.semester.rows.size} 次课", style = MaterialTheme.typography.bodySmall)
        snapshot.semester.periods.forEachIndexed { index, period ->
            Text("第 ${index + 1} 节 ${period.start}–${period.end}", style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable
private fun SemesterCloudLesson(index: Int, lesson: Lesson) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text("${index + 1}. ${lesson.title}", fontWeight = FontWeight.Medium)
        Text("${lesson.date} · 第 ${lesson.week} 周", style = MaterialTheme.typography.bodySmall)
        if (lesson.hasClockTime) Text("${lesson.start}–${lesson.end}", style = MaterialTheme.typography.bodySmall)
        if (lesson.periodStart != null) Text("第 ${lesson.periodStart}–${lesson.periodEnd} 节", style = MaterialTheme.typography.bodySmall)
        if (lesson.location.isNotEmpty()) Text("地点 ${lesson.location}", style = MaterialTheme.typography.bodySmall)
        if (lesson.teacher.isNotEmpty()) Text("教师 ${lesson.teacher}", style = MaterialTheme.typography.bodySmall)
    }
}
