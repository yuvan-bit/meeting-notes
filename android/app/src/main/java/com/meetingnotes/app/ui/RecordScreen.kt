package com.meetingnotes.app.ui

import com.meetingnotes.app.ui.theme.AdaptiveShape
import com.meetingnotes.app.ui.theme.LocalCutawayUi
import com.meetingnotes.app.ui.cutaway.CutawayRecordContent

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.meetingnotes.app.MeetingApp
import com.meetingnotes.app.R
import com.meetingnotes.app.data.LocalRecording
import com.meetingnotes.app.RecordingAutoTitleSync
import com.meetingnotes.app.course.RecordingAutoTitle
import com.meetingnotes.app.course.RecordingCourseAssociationDialog
import com.meetingnotes.app.recording.RecordingService
import com.meetingnotes.app.upload.UploadScheduler
import com.meetingnotes.app.util.formatBytes
import com.meetingnotes.app.util.formatDuration
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RecordScreen() {
    val context = LocalContext.current
    val container = (context.applicationContext as MeetingApp).container
    val recordingState by container.recordingController.state.collectAsState()
    val recordings by container.recordings.items.collectAsState()

    var title by rememberSaveable { mutableStateOf("") }
    var contentType by rememberSaveable { mutableStateOf("auto") }
    var notice by remember { mutableStateOf<String?>(null) }
    var confirmStartWithoutNotifications by rememberSaveable { mutableStateOf(false) }
    var confirmDiscard by rememberSaveable { mutableStateOf(false) }
    var processingRecording by remember { mutableStateOf<LocalRecording?>(null) }
    var courseRecording by remember { mutableStateOf<LocalRecording?>(null) }
    var cloudRecording by remember { mutableStateOf<LocalRecording?>(null) }

    // Backfill unnamed recordings from the local timetable and retry any pending server renames.
    LaunchedEffect(container) {
        runCatching { RecordingAutoTitleSync.run(container) }
    }

    LaunchedEffect(recordingState.error) {
        val message = recordingState.error
        if (!message.isNullOrBlank()) {
            notice = message
            container.recordingController.clearError()
        }
    }
    LaunchedEffect(recordingState.notice) {
        val message = recordingState.notice
        if (!message.isNullOrBlank()) {
            notice = message
            container.recordingController.clearNotice()
        }
    }

    val startRecording: (notificationGranted: Boolean) -> Unit = { notificationGranted ->
        val manualTitle = title.trim().takeIf { it.isNotEmpty() }
        val finalTitle = manualTitle ?: run {
            val snapshot = runCatching { container.semesterLocalStore.readCurrent().snapshot }.getOrNull()
            RecordingAutoTitle.titleFor(System.currentTimeMillis(), snapshot?.semester, snapshot?.timezone)
        }
        RecordingService.start(context, finalTitle, contentType, titleAuto = manualTitle == null)
        if (Build.VERSION.SDK_INT >= 33 && !notificationGranted) {
            notice = "录音已开始，但通知权限未开启；切到后台或锁屏后，录音状态可能不易查看。可在系统设置中开启通知。"
        }
    }

    val openNotificationSettings: () -> Unit = {
        confirmStartWithoutNotifications = false
        notice = "在系统设置中开启通知后，返回此页再点开始录音。"
        val packageUri = Uri.fromParts("package", context.packageName, null)
        val settingsIntent = if (Build.VERSION.SDK_INT >= 26) {
            Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
        } else {
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, packageUri)
        }
        runCatching { context.startActivity(settingsIntent) }
            .recoverCatching { context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, packageUri)) }
            .onFailure { notice = "无法打开通知设置，请在系统设置的应用权限中查找本应用。" }
    }

    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) startRecording(true) else confirmStartWithoutNotifications = true
    }

    val beginRecording: () -> Unit = {
        val notificationsGranted = Build.VERSION.SDK_INT < 33 ||
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS,
            ) == PackageManager.PERMISSION_GRANTED
        if (!notificationsGranted) {
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            startRecording(true)
        }
    }

    val micPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            beginRecording()
        } else {
            notice = "需要麦克风权限才能录音"
        }
    }

    val onMainButton: () -> Unit = {
        if (recordingState.active) {
            RecordingService.stop(context)
        } else {
            val granted = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.RECORD_AUDIO,
            ) == PackageManager.PERMISSION_GRANTED
            if (granted) beginRecording() else micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    if (confirmStartWithoutNotifications) {
        AlertDialog(
            onDismissRequest = {
                confirmStartWithoutNotifications = false
                notice = "未开启通知，录音尚未开始。你可以先到系统设置中开启通知。"
            },
            title = { Text("仍要开始录音吗？") },
            text = { Text("没有通知权限时，录音仍可继续，但切到后台或锁屏后，录音状态可能不易查看。") },
            confirmButton = {
                TextButton(onClick = {
                    confirmStartWithoutNotifications = false
                    startRecording(false)
                }) { Text("仍要录音") }
            },
            dismissButton = {
                Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                    TextButton(onClick = openNotificationSettings) { Text("前往设置") }
                    TextButton(onClick = {
                        confirmStartWithoutNotifications = false
                        notice = "未开启通知，录音尚未开始。"
                    }) { Text("暂不录音") }
                }
            },
        )
    }

    if (LocalCutawayUi.current) {
        CutawayRecordContent(
            state = recordingState,
            recordings = recordings,
            title = title,
            onTitleChange = { title = it.take(80) },
            contentType = contentType,
            onContentTypeChange = { contentType = it },
            notice = notice,
            onDismissNotice = { notice = null },
            onMainButton = onMainButton,
            onPauseResume = {
                if (recordingState.paused) RecordingService.resume(context)
                else RecordingService.pause(context)
            },
            onDiscard = { confirmDiscard = true },
            onProcessingDetails = { processingRecording = it },
            onCourseAssociation = { courseRecording = it },
            onCloudClassification = { cloudRecording = it },
            onRetry = { recording ->
                container.recordings.markRetry(recording.id, "")
                UploadScheduler.enqueue(context, recording.id, replace = true)
            },
        )
    } else {
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 18.dp, end = 18.dp, top = 17.dp, bottom = 32.dp),
        verticalArrangement = Arrangement.spacedBy(11.dp),
    ) {
        item {
            BoxWithConstraints(Modifier.fillMaxWidth()) {
                if (maxWidth < 400.dp || LocalDensity.current.fontScale >= 1.3f) {
                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        RecordingPageHeading()
                        LocalRecordingStorageBadge()
                    }
                } else {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(16.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RecordingPageHeading(Modifier.weight(1f))
                        LocalRecordingStorageBadge()
                    }
                }
            }
        }

        item {
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                shape = AdaptiveShape(RoundedCornerShape(24.dp)),
                elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
            ) {
                Column(
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 15.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(if (recordingState.active) "正在录制" else "新建录音", style = MaterialTheme.typography.titleLarge)
                            Text(
                                if (recordingState.active) "音频持续保存在本机" else "标题可留空，将按日期、时间和课程表自动命名",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        WaveformMark(Modifier.size(width = 78.dp, height = 28.dp), recordingState.active && !recordingState.paused)
                    }
                    OutlinedTextField(
                        value = title,
                        onValueChange = { title = it.take(80) },
                        label = { Text("本次主题（可留空）") },
                        placeholder = { Text("例如：产品评审 / 线性代数第 5 讲") },
                        singleLine = true,
                        enabled = !recordingState.active,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        listOf(
                            "auto" to "自动识别",
                            "meeting" to "会议",
                            "course" to "课程",
                        ).forEach { (value, label) ->
                            FilterChip(
                                selected = contentType == value,
                                onClick = { contentType = value },
                                enabled = !recordingState.active,
                                label = { Text(label) },
                            )
                        }
                    }

                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 2.dp, bottom = 4.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Box(
                                modifier = Modifier
                                    .size(132.dp)
                                    .clickable(role = Role.Button, onClick = onMainButton)
                                    .semantics {
                                        contentDescription = if (recordingState.active) "停止录音" else "开始录音"
                                        stateDescription = when {
                                            recordingState.paused -> "录音已暂停"
                                            recordingState.active -> "正在录音"
                                            else -> "未开始录音"
                                        }
                                    }
                                    .background(
                                    if (recordingState.active) MaterialTheme.colorScheme.errorContainer
                                    else MaterialTheme.colorScheme.primaryContainer,
                                    CircleShape,
                                ),
                                contentAlignment = Alignment.Center,
                            ) {
                                Box(
                                    modifier = Modifier.size(102.dp).background(
                                        if (recordingState.active) MaterialTheme.colorScheme.error
                                        else MaterialTheme.colorScheme.primary,
                                        CircleShape,
                                    ),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Icon(
                                        imageVector = if (recordingState.active) Icons.Filled.Stop else Icons.Filled.Mic,
                                        contentDescription = null,
                                        tint = Color.White,
                                        modifier = Modifier.size(44.dp),
                                    )
                                }
                            }
                            Spacer(Modifier.height(12.dp))
                            if (recordingState.active) {
                                Text(
                                    formatDuration(recordingState.elapsedMs),
                                    style = MaterialTheme.typography.headlineSmall,
                                    fontWeight = FontWeight.Bold,
                                )
                                Text(
                                    if (recordingState.paused) {
                                        "已暂停 · 音频仍保存在本机"
                                    } else if (recordingState.noSignal) {
                                        "连续 15 秒未检测到声音，请检查麦克风开关或其他录音应用"
                                    } else {
                                        "正在录音 · 已保存在本机"
                                    },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = if (recordingState.noSignal) MaterialTheme.colorScheme.error
                                        else MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                Row(
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    TextButton(
                                        onClick = {
                                            if (recordingState.paused) {
                                                RecordingService.resume(context)
                                            } else {
                                                RecordingService.pause(context)
                                            }
                                        }
                                    ) {
                                        Icon(
                                            imageVector = if (recordingState.paused) {
                                                Icons.Filled.PlayArrow
                                            } else {
                                                Icons.Filled.Pause
                                            },
                                            contentDescription = null,
                                            modifier = Modifier.size(18.dp),
                                        )
                                        Spacer(Modifier.size(4.dp))
                                        Text(if (recordingState.paused) "继续录音" else "暂停录音")
                                    }
                                        TextButton(onClick = { confirmDiscard = true }) {
                                        Text("放弃本次录音", color = MaterialTheme.colorScheme.error)
                                    }
                                }
                            } else {
                                Text(
                                    "轻触开始录音",
                                    style = MaterialTheme.typography.titleMedium,
                                )
                                Text(
                                    "停止后自动加入上传队列",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }
            }
        }

        if (notice != null) {
            item {
                Card(
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.errorContainer
                    )
                ) {
                    Row(
                        modifier = Modifier.padding(start = 16.dp, end = 8.dp, top = 4.dp, bottom = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            notice.orEmpty(),
                            modifier = Modifier.weight(1f),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onErrorContainer,
                        )
                        TextButton(onClick = { notice = null }) { Text("知道了") }
                    }
                }
            }
        }

        item {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 8.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("本机录音", style = MaterialTheme.typography.titleMedium)
                Text(
                    "${recordings.count { it.status != LocalRecording.STATUS_UPLOADED }} 条待同步 / 共 ${recordings.size} 条",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        val sorted = recordings.sortedByDescending { it.createdAtMs }
        if (sorted.isEmpty()) {
            item {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 36.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(
                        "还没有录音",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        "会议或上课前，点一下上方按钮",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        } else {
            items(sorted, key = { it.id }) { recording ->
                RecordingCard(
                    recording = recording,
                    onProcessingDetails = { processingRecording = recording },
                    onCourseAssociation = { courseRecording = recording },
                    onCloudClassification = { cloudRecording = recording },
                    onRetry = {
                        container.recordings.markRetry(recording.id, "")
                        UploadScheduler.enqueue(context, recording.id, replace = true)
                    },
                )
            }
        }

        item {
            Text(
                "音频上传后进入处理队列，完成后可在“笔记”中查看。处理时间取决于已配置服务的可用情况；音频保留与存储空间以服务器实际设置为准。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 12.dp),
            )
        }
    }
    }
    courseRecording?.let { recording ->
        RecordingCourseAssociationDialog(
            recording, container.semesterLocalStore, container.recordingCourseAssociations,
            onClose = { courseRecording = null },
        )
    }
    cloudRecording?.let { recording ->
        CloudClassificationDialog(recording,
            onClose = { cloudRecording = null },
            onOpenLocal = { cloudRecording = null; courseRecording = recording },
        )
    }
    processingRecording?.let { recording ->
        val serverId = recording.serverRecordingId
        if (!serverId.isNullOrBlank()) {
            ProcessingDialog(
                api = container.api,
                recordingId = serverId,
                title = recording.title,
                onDismiss = { processingRecording = null },
            )
        }
    }
    if (confirmDiscard) {
        AlertDialog(
            onDismissRequest = { confirmDiscard = false },
            title = { Text("放弃这段录音？") },
            text = { Text("当前录音将被删除，已保存的其他录音不会受影响。") },
            confirmButton = {
                TextButton(onClick = {
                    confirmDiscard = false
                    RecordingService.cancel(context)
                }) { Text("放弃录音", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { confirmDiscard = false }) { Text("继续录音") }
            },
        )
    }
}

@Composable
private fun RecordingPageHeading(modifier: Modifier = Modifier) {
    Column(modifier) {
        Text("${stringResource(R.string.app_name)} · 现场记录", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.secondary)
        Text("录音", style = MaterialTheme.typography.headlineLarge)
        Text(
            "随手记录声音，整理日常思绪",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun LocalRecordingStorageBadge() {
    Surface(
        shape = AdaptiveShape(RoundedCornerShape(50)),
        color = MaterialTheme.colorScheme.primaryContainer,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 11.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(Modifier.size(7.dp).background(Color(0xFF2E9E5B), CircleShape))
            Spacer(Modifier.size(6.dp))
            Column {
                Text("录音保存", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onPrimaryContainer)
                Text(
                    "优先保存在本机",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                )
            }
        }
    }
}

@Composable
@OptIn(ExperimentalLayoutApi::class)
private fun RecordingCard(
    recording: LocalRecording,
    onProcessingDetails: () -> Unit,
    onCourseAssociation: () -> Unit,
    onCloudClassification: () -> Unit,
    onRetry: () -> Unit,
) {
    val canViewProcessing = recording.status == LocalRecording.STATUS_UPLOADED &&
        !recording.serverRecordingId.isNullOrBlank()
    val date = remember(recording.createdAtMs) {
        SimpleDateFormat("MM-dd HH:mm", Locale.CHINA).format(Date(recording.createdAtMs))
    }
    val size = remember(recording.filePath) {
        runCatching { File(recording.filePath).length() }.getOrDefault(0L)
    }
    Card(
        modifier = if (canViewProcessing) Modifier.clickable(role = Role.Button, onClick = onProcessingDetails) else Modifier,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        shape = AdaptiveShape(RoundedCornerShape(18.dp)),
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        recording.title,
                        style = MaterialTheme.typography.titleSmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        "$date · ${formatDuration(recording.durationMs)} · ${formatBytes(size)}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                StatusBadge(recording.status)
            }
            if (canViewProcessing) {
                Text(
                    "点按查看转写与总结进度",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.padding(top = 6.dp),
                )
            }
            if (!recording.error.isNullOrBlank()) {
                Text(
                    recording.error,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.padding(top = 6.dp),
                )
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                TextButton(onClick = onCourseAssociation) { Text("本机课程归类") }
                if (!recording.serverRecordingId.isNullOrBlank()) TextButton(onClick = onCloudClassification) { Text("云端分类") }
            }
            if (recording.status == LocalRecording.STATUS_FAILED ||
                (recording.status == LocalRecording.STATUS_RECORDED && !recording.error.isNullOrBlank())
            ) {
                TextButton(onClick = onRetry) { Text("重试上传") }
            }
        }
    }
}

@Composable
private fun StatusBadge(status: String) {
    val (label, background, content) = when (status) {
        LocalRecording.STATUS_UPLOADED -> Triple(
            "已上传",
            MaterialTheme.colorScheme.primaryContainer,
            MaterialTheme.colorScheme.onPrimaryContainer,
        )
        LocalRecording.STATUS_UPLOADING -> Triple(
            "上传中",
            MaterialTheme.colorScheme.secondaryContainer,
            MaterialTheme.colorScheme.onSecondaryContainer,
        )
        LocalRecording.STATUS_FAILED -> Triple(
            "上传失败",
            MaterialTheme.colorScheme.errorContainer,
            MaterialTheme.colorScheme.onErrorContainer,
        )
        else -> Triple("待上传", MaterialTheme.colorScheme.surfaceVariant, MaterialTheme.colorScheme.onSurfaceVariant)
    }
    Surface(shape = AdaptiveShape(RoundedCornerShape(50)), color = background) {
        Text(
            label,
            style = MaterialTheme.typography.labelSmall,
            color = content,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
        )
    }
}

@Composable
private fun WaveformMark(modifier: Modifier = Modifier, active: Boolean) {
    val primary = MaterialTheme.colorScheme.primary
    val accent = MaterialTheme.colorScheme.secondary
    Canvas(modifier) {
        val heights = listOf(
            0.22f, 0.42f, 0.68f, 0.34f, 0.86f, 0.52f, 0.31f, 0.72f, 0.95f, 0.44f,
            0.64f, 0.29f, 0.78f, 0.48f, 0.32f, 0.62f, 0.88f, 0.38f, 0.57f, 0.25f,
        )
        val barWidth = size.width / (heights.size * 1.75f)
        val gap = (size.width - barWidth * heights.size) / (heights.size - 1)
        heights.forEachIndexed { index, factor ->
            val barHeight = size.height * factor
            drawRoundRect(
                color = if (index % 5 == 3) {
                    accent.copy(alpha = if (active) 1f else 0.72f)
                } else {
                    primary.copy(alpha = if (active) 1f else 0.7f)
                },
                topLeft = Offset(index * (barWidth + gap), (size.height - barHeight) / 2),
                size = Size(barWidth, barHeight),
                cornerRadius = androidx.compose.ui.geometry.CornerRadius(barWidth / 2),
            )
        }
    }
}
