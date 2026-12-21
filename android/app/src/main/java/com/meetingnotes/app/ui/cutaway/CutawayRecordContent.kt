package com.meetingnotes.app.ui.cutaway

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MoreHoriz
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.meetingnotes.app.data.LocalRecording
import com.meetingnotes.app.recording.RecordingUiState
import com.meetingnotes.app.util.formatBytes
import com.meetingnotes.app.util.formatDuration
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Alternate presentation only. The caller owns recording permissions, service actions and dialogs. */
@Composable
fun CutawayRecordContent(
    state: RecordingUiState,
    recordings: List<LocalRecording>,
    title: String,
    onTitleChange: (String) -> Unit,
    contentType: String,
    onContentTypeChange: (String) -> Unit,
    notice: String?,
    onDismissNotice: () -> Unit,
    onMainButton: () -> Unit,
    onPauseResume: () -> Unit,
    onDiscard: () -> Unit,
    onProcessingDetails: (LocalRecording) -> Unit,
    onCourseAssociation: (LocalRecording) -> Unit,
    onCloudClassification: (LocalRecording) -> Unit,
    onRetry: (LocalRecording) -> Unit,
) {
    val sorted = remember(recordings) { recordings.sortedByDescending { it.createdAtMs } }
    val pending = recordings.count { it.status != LocalRecording.STATUS_UPLOADED }
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(bottom = 32.dp),
    ) {
        item(key = "studio") {
            RecordingStudio(
                state = state,
                title = title,
                onTitleChange = onTitleChange,
                contentType = contentType,
                onContentTypeChange = onContentTypeChange,
                onMainButton = onMainButton,
                onPauseResume = onPauseResume,
                onDiscard = onDiscard,
            )
        }
        if (notice != null) {
            item(key = "notice") {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 22.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(Modifier.width(2.dp).height(32.dp).background(MaterialTheme.colorScheme.error))
                    Text(
                        notice,
                        Modifier.weight(1f).padding(start = 12.dp),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    IconButton(onClick = onDismissNotice) {
                        Icon(Icons.Filled.Close, "关闭提示", modifier = Modifier.size(20.dp))
                    }
                }
            }
        }
        item(key = "index") {
            Column(Modifier.fillMaxWidth().padding(start = 22.dp, end = 22.dp, top = 27.dp, bottom = 8.dp)) {
                Row(verticalAlignment = Alignment.Bottom) {
                    Text("本机", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                    Spacer(Modifier.weight(1f))
                    CutawayCaption("${recordings.size.toString().padStart(2, '0')} / $pending 待同步")
                }
                Spacer(Modifier.height(14.dp))
                CutawayRule()
            }
        }
        if (sorted.isEmpty()) {
            item(key = "empty") {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 22.dp, vertical = 22.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    EmptySoundSlice(Modifier.size(58.dp))
                    Text(
                        "暂无录音",
                        Modifier.padding(start = 20.dp),
                        style = MaterialTheme.typography.titleSmall,
                    )
                }
            }
        } else {
            itemsIndexed(sorted, key = { _, recording -> recording.id }) { index, recording ->
                RecordingIndexRow(
                    index = index + 1,
                    recording = recording,
                    onProcessingDetails = { onProcessingDetails(recording) },
                    onCourseAssociation = { onCourseAssociation(recording) },
                    onCloudClassification = { onCloudClassification(recording) },
                    onRetry = { onRetry(recording) },
                )
            }
        }
        item(key = "footer") {
            Text(
                "停止后自动上传，处理结果见笔记。",
                Modifier.padding(start = 22.dp, end = 22.dp, top = 18.dp),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun RecordingStudio(
    state: RecordingUiState,
    title: String,
    onTitleChange: (String) -> Unit,
    contentType: String,
    onContentTypeChange: (String) -> Unit,
    onMainButton: () -> Unit,
    onPauseResume: () -> Unit,
    onDiscard: () -> Unit,
) {
    val paper = CutawayPalette.Paper
    val ink = CutawayPalette.Ink
    val dark = CutawayPalette.Dark
    val muted = paper.copy(alpha = 0.62f)
    val line = paper.copy(alpha = 0.24f)
    var settingsOpen by rememberSaveable { mutableStateOf(false) }
    val type = when (if (state.active) state.contentType else contentType) {
        "course" -> "课程"
        "meeting" -> "会议"
        else -> "自动"
    }
    Surface(color = dark, contentColor = paper) {
        Column(Modifier.fillMaxWidth()) {
            Row(
                Modifier.fillMaxWidth().padding(start = 22.dp, end = 12.dp, top = 13.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                CutawayCaption("01 / 声音采集 · $type", color = muted)
                Spacer(Modifier.weight(1f))
                IconButton(onClick = { settingsOpen = !settingsOpen }) {
                    Icon(
                        Icons.Filled.Tune,
                        contentDescription = if (settingsOpen) "收起录音设置" else "录音设置",
                        tint = paper,
                        modifier = Modifier.size(21.dp),
                    )
                }
            }
            BoxWithConstraints(
                Modifier.fillMaxWidth().clipToBounds(),
            ) {
                val compact = maxWidth < 360.dp
                val artHeight = (maxWidth * 0.81f).coerceIn(220.dp, 350.dp)
                Box(Modifier.fillMaxWidth().height(artHeight)) {
                    CutawayIris(
                        modifier = Modifier
                            .size(artHeight * .92f)
                            .align(Alignment.CenterStart)
                            .offset(x = if (compact) (-40).dp else (-26).dp, y = 4.dp),
                        active = state.active && !state.paused,
                        dark = true,
                        rayLength = .55f,
                    )
                    Column(
                        Modifier.align(Alignment.TopEnd).padding(top = 12.dp, end = 23.dp),
                        horizontalAlignment = Alignment.End,
                    ) {
                        Text(
                            "声\n音",
                            color = paper,
                            fontSize = if (compact) 40.sp else 48.sp,
                            lineHeight = if (compact) 46.sp else 54.sp,
                            fontWeight = FontWeight.Black,
                        )
                        Box(Modifier.padding(top = 13.dp).width(1.dp).height(42.dp).background(line))
                    }
                }
            }
            Column(Modifier.fillMaxWidth().padding(horizontal = 22.dp)) {
                HorizontalDivider(color = line)
                Spacer(Modifier.height(15.dp))
                BoxWithConstraints(Modifier.fillMaxWidth()) {
                    val availableWidth = maxWidth
                    val largeType = LocalDensity.current.fontScale >= 1.5f
                    val duration = formatDuration(if (state.active) state.elapsedMs else 0L)
                    Column {
                        Text(
                            duration,
                            color = paper,
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.Light,
                            fontSize = when {
                                largeType -> 36.sp
                                availableWidth < 320.dp || duration.length > 5 -> 47.sp
                                else -> 60.sp
                            },
                            lineHeight = if (largeType) 44.sp else 66.sp,
                            letterSpacing = (-3).sp,
                        )
                        Row(
                            Modifier.padding(top = 3.dp, bottom = 17.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Box(
                                Modifier.size(5.dp).background(
                                    when {
                                        state.noSignal && state.active -> Color(0xFFF2C230)
                                        state.active && !state.paused -> Color(0xFFE4572E)
                                        else -> muted
                                    },
                                    CircleShape,
                                ),
                            )
                            Text(
                                when {
                                    state.paused -> "已暂停 · 本机保存"
                                    state.active && state.noSignal -> "未检测到声音，请检查麦克风"
                                    state.active -> "正在录音 · 本机保存"
                                    else -> "准备就绪"
                                },
                                color = if (state.noSignal && state.active) Color(0xFFF2C230) else muted,
                                modifier = Modifier.padding(start = 8.dp),
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                    }
                }
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Row(
                        Modifier.weight(1f)
                            .background(paper)
                            .clickable(role = Role.Button, onClick = onMainButton)
                            .semantics {
                                contentDescription = if (state.active) "停止并保存录音" else "开始录音"
                                stateDescription = when {
                                    state.paused -> "录音已暂停"
                                    state.active -> "正在录音"
                                    else -> "未开始录音"
                                }
                            }
                            .heightIn(min = 60.dp)
                            .padding(horizontal = 18.dp, vertical = 13.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.Center,
                    ) {
                        Icon(
                            if (state.active) Icons.Filled.Stop else Icons.Filled.Mic,
                            null,
                            tint = ink,
                            modifier = Modifier.size(23.dp),
                        )
                        Text(
                            if (state.active) "停止并保存" else "开始录音",
                            Modifier.padding(start = 10.dp),
                            color = ink,
                            style = MaterialTheme.typography.titleSmall,
                        )
                    }
                    if (state.active) {
                        Box(
                            Modifier.border(1.dp, line)
                                .clickable(role = Role.Button, onClick = onPauseResume)
                                .semantics { contentDescription = if (state.paused) "继续录音" else "暂停录音" }
                                .size(60.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                if (state.paused) Icons.Filled.PlayArrow else Icons.Filled.Pause,
                                null,
                                tint = paper,
                                modifier = Modifier.size(25.dp),
                            )
                        }
                    }
                }
                Row(
                    Modifier.fillMaxWidth().padding(top = 3.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    TextButton(onClick = { settingsOpen = !settingsOpen }) {
                        Text(
                            if (state.active) "本次录音" else if (title.isBlank()) "$type · 添加主题" else "$type · $title",
                            color = muted,
                            style = MaterialTheme.typography.bodySmall,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                        Icon(
                            if (settingsOpen) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore,
                            null,
                            tint = muted,
                            modifier = Modifier.size(16.dp),
                        )
                    }
                    Spacer(Modifier.weight(1f))
                    if (state.active) {
                        TextButton(onClick = onDiscard) {
                            Text("放弃", color = muted, style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
                Spacer(Modifier.height(4.dp))
            }
            AnimatedVisibility(visible = settingsOpen) {
                Surface(color = MaterialTheme.colorScheme.surface, contentColor = MaterialTheme.colorScheme.onSurface) {
                    RecordingOptions(
                        active = state.active,
                        title = if (state.active) state.title else title,
                        onTitleChange = onTitleChange,
                        contentType = if (state.active) state.contentType else contentType,
                        onContentTypeChange = onContentTypeChange,
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun RecordingOptions(
    active: Boolean,
    title: String,
    onTitleChange: (String) -> Unit,
    contentType: String,
    onContentTypeChange: (String) -> Unit,
) {
    Column(Modifier.fillMaxWidth().padding(22.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        OutlinedTextField(
            value = title,
            onValueChange = onTitleChange,
            enabled = !active,
            singleLine = true,
            label = { Text("主题（可留空）") },
            modifier = Modifier.fillMaxWidth(),
            shape = RectangleShape,
        )
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf("auto" to "自动", "meeting" to "会议", "course" to "课程").forEach { (value, label) ->
                val selected = contentType == value
                Surface(
                    color = if (selected) MaterialTheme.colorScheme.onSurface else Color.Transparent,
                    contentColor = if (selected) MaterialTheme.colorScheme.surface else MaterialTheme.colorScheme.onSurface,
                    border = androidx.compose.foundation.BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                    onClick = { onContentTypeChange(value) },
                    enabled = !active,
                    shape = RectangleShape,
                    modifier = Modifier.semantics {
                        stateDescription = if (selected) "已选择" else "未选择"
                    },
                ) {
                    Text(label, Modifier.padding(horizontal = 18.dp, vertical = 13.dp), style = MaterialTheme.typography.labelLarge)
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun RecordingIndexRow(
    index: Int,
    recording: LocalRecording,
    onProcessingDetails: () -> Unit,
    onCourseAssociation: () -> Unit,
    onCloudClassification: () -> Unit,
    onRetry: () -> Unit,
) {
    var expanded by rememberSaveable(recording.id) { mutableStateOf(false) }
    val canViewProcessing = recording.status == LocalRecording.STATUS_UPLOADED && !recording.serverRecordingId.isNullOrBlank()
    val date = remember(recording.createdAtMs) {
        SimpleDateFormat("MM.dd / HH:mm", Locale.CHINA).format(Date(recording.createdAtMs))
    }
    val size = remember(recording.filePath) {
        runCatching { File(recording.filePath).length() }.getOrDefault(0L)
    }
    val label = when (recording.status) {
        LocalRecording.STATUS_UPLOADED -> "已上传"
        LocalRecording.STATUS_UPLOADING -> "上传中"
        LocalRecording.STATUS_FAILED -> "上传失败"
        else -> "待上传"
    }
    Column(Modifier.fillMaxWidth().padding(horizontal = 22.dp)) {
        Row(
            Modifier.fillMaxWidth()
                .clickable(role = Role.Button, onClick = { if (canViewProcessing) onProcessingDetails() else expanded = !expanded })
                .padding(top = 15.dp, bottom = 12.dp),
            verticalAlignment = Alignment.Top,
        ) {
            CutawayCaption(index.toString().padStart(2, '0'), Modifier.width(34.dp).padding(top = 3.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    recording.title,
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                CutawayCaption("$date · ${formatDuration(recording.durationMs)}", Modifier.padding(top = 6.dp))
                Text(
                    label,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (recording.status == LocalRecording.STATUS_FAILED) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 4.dp),
                )
            }
            IconButton(
                onClick = { expanded = !expanded },
                modifier = Modifier.size(48.dp),
            ) {
                Icon(
                    if (expanded) Icons.Filled.ExpandLess else Icons.Filled.MoreHoriz,
                    if (expanded) "收起录音操作" else "录音操作：${recording.title}",
                    modifier = Modifier.size(20.dp),
                )
            }
        }
        AnimatedVisibility(visible = expanded) {
            Column(Modifier.padding(start = 34.dp, bottom = 10.dp)) {
                CutawayCaption(formatBytes(size))
                if (!recording.error.isNullOrBlank()) {
                    Text(
                        recording.error,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.padding(top = 5.dp),
                    )
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                    if (canViewProcessing) TextButton(onClick = onProcessingDetails) { Text("处理进度") }
                    TextButton(onClick = onCourseAssociation) { Text("本机归课") }
                    if (!recording.serverRecordingId.isNullOrBlank()) TextButton(onClick = onCloudClassification) { Text("云端分类") }
                    if (recording.status == LocalRecording.STATUS_FAILED ||
                        (recording.status == LocalRecording.STATUS_RECORDED && !recording.error.isNullOrBlank())
                    ) {
                        TextButton(onClick = onRetry) { Text("重试上传") }
                    }
                }
            }
        }
        CutawayRule()
    }
}

@Composable
private fun EmptySoundSlice(modifier: Modifier) {
    val ink = MaterialTheme.colorScheme.onSurface
    Canvas(modifier) {
        val mid = size.height / 2f
        val step = size.width / 12f
        repeat(13) { index ->
            val length = if (index in 4..8) size.height * (0.25f + (index % 3) * 0.17f) else size.height * 0.12f
            drawLine(ink.copy(alpha = if (index in 4..8) 0.82f else 0.28f), Offset(index * step, mid - length / 2f), Offset(index * step, mid + length / 2f), strokeWidth = step * 0.28f)
        }
    }
}
