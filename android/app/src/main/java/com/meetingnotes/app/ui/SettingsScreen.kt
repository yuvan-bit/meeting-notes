package com.meetingnotes.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.border
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.CalendarMonth
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.meetingnotes.app.BuildConfig
import com.meetingnotes.app.MeetingApp
import com.meetingnotes.app.R
import com.meetingnotes.app.data.MeResponse
import com.meetingnotes.app.data.ApiException
import com.meetingnotes.app.data.UiStyle
import com.meetingnotes.app.data.formatBriefingTimeLabel
import com.meetingnotes.app.notify.DailyBriefingScheduler
import com.meetingnotes.app.ui.cutaway.CutawayCaption
import com.meetingnotes.app.ui.cutaway.CutawayIris
import com.meetingnotes.app.ui.cutaway.CutawayPalette
import com.meetingnotes.app.ui.cutaway.CutawaySpectrum
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
fun SettingsScreen(
    onUnpaired: () -> Unit,
    onOpenCapture: () -> Unit = {},
    onOpenDiagnostics: () -> Unit = {},
    onOpenSemester: () -> Unit = {},
    onOpenDesign: () -> Unit = {},
    onBack: (() -> Unit)? = null,
) {
    val context = LocalContext.current
    val container = (context.applicationContext as MeetingApp).container
    val updateState by container.updates.state.collectAsState()
    val uiStyle by container.settings.uiStyleState.collectAsState()
    val cutawayMode = uiStyle == UiStyle.CUTAWAY
    val compactControls = LocalConfiguration.current.screenWidthDp <= 360 || LocalDensity.current.fontScale >= 1.5f
    val settingsCardBorder = if (cutawayMode) {
        BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = .72f))
    } else null
    val scope = rememberCoroutineScope()

    var installNotice by remember { mutableStateOf<String?>(null) }
    var me by remember { mutableStateOf<MeResponse?>(null) }
    var checking by remember { mutableStateOf(false) }
    var checkError by remember { mutableStateOf<String?>(null) }
    var reloadKey by remember { mutableIntStateOf(0) }
    var confirmUnpair by remember { mutableStateOf(false) }
    var showServerClock by remember { mutableStateOf(false) }
    var briefingEnabled by remember { mutableStateOf(container.settings.briefingEnabled) }
    var briefingTime by remember { mutableIntStateOf(container.settings.briefingTimeMinutes) }
    var showBriefingTime by remember { mutableStateOf(false) }

    LaunchedEffect(reloadKey) {
        checking = true
        checkError = null
        try {
            me = container.api.me()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (e: Exception) {
            me = null
            checkError = when {
                !container.settings.isPaired -> "登录状态已失效，请重新登录"
                e is ApiException -> e.message ?: "暂时无法连接，已缓存资料仍可离线使用"
                else -> "暂时无法连接，已缓存资料仍可离线使用"
            }
        } finally {
            checking = false
        }
    }

    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        LazyColumn(
            modifier = Modifier.widthIn(max = 760.dp).fillMaxSize(),
            contentPadding = PaddingValues(start = if (cutawayMode) 16.dp else 18.dp, end = if (cutawayMode) 16.dp else 18.dp, top = if (cutawayMode) 10.dp else 17.dp, bottom = 32.dp),
            verticalArrangement = Arrangement.spacedBy(if (cutawayMode) 10.dp else 12.dp),
        ) {
        item {
            if (cutawayMode) {
                CutawaySettingsMasthead(onBack)
            } else {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    if (onBack != null) IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "返回") }
                    BrandMark(Modifier.size(58.dp))
                    Column(Modifier.weight(1f)) {
                        Text(
                            "${stringResource(R.string.app_name)} · ${stringResource(R.string.brand_english_name)}",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.secondary,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Text("设置", style = MaterialTheme.typography.headlineLarge)
                        Text(
                            "课表、任务识别身份、连接与设备",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }

        item {
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
                shape = if (cutawayMode) RectangleShape else MaterialTheme.shapes.medium,
                border = settingsCardBorder,
            ) {
                Column(
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            if (cutawayMode) {
                                CutawayCaption("01  /  视觉系统", color = MaterialTheme.colorScheme.onSurfaceVariant)
                                Text("界面样式", style = MaterialTheme.typography.titleLarge)
                            } else {
                                Text("界面样式", style = MaterialTheme.typography.titleMedium)
                                Text(
                                    "随时切换，不影响资料。",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                        if (cutawayMode) {
                            OutlinedButton(
                                onClick = onOpenDesign,
                                modifier = Modifier.size(48.dp),
                                shape = RectangleShape,
                                contentPadding = PaddingValues(0.dp),
                            ) {
                                Icon(Icons.AutoMirrored.Filled.ArrowForward, contentDescription = "展开设计预览")
                            }
                        } else {
                            OutlinedButton(onClick = onOpenDesign) { Text("预览") }
                        }
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth().selectableGroup(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        UiStyleChoice(
                            label = "纸墨",
                            hint = "默认 · 温和清晰",
                            cutaway = false,
                            selected = uiStyle == UiStyle.EXISTING,
                            onClick = { container.settings.setUiStyle(UiStyle.EXISTING) },
                            modifier = Modifier.weight(1f),
                        )
                        UiStyleChoice(
                            label = "剖象",
                            hint = "可选 · 个性强烈",
                            cutaway = true,
                            selected = uiStyle == UiStyle.CUTAWAY,
                            onClick = { container.settings.setUiStyle(UiStyle.CUTAWAY) },
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
            }
        }

        item {
            FilledTonalButton(
                onClick = onOpenSemester,
                modifier = Modifier.fillMaxWidth(),
                shape = if (cutawayMode) RectangleShape else ButtonDefaults.shape,
                contentPadding = PaddingValues(horizontal = 17.dp, vertical = 16.dp),
            ) {
                Icon(Icons.Filled.CalendarMonth, contentDescription = null)
                Spacer(Modifier.size(12.dp))
                Column(Modifier.weight(1f), horizontalAlignment = Alignment.Start) {
                    Text("学期课表", style = MaterialTheme.typography.titleMedium)
                    Text(
                        if (cutawayMode) "周视图" else "导入课程并查看每周安排",
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                Icon(Icons.AutoMirrored.Filled.ArrowForward, contentDescription = null)
            }
        }

        item {
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                elevation = CardDefaults.cardElevation(defaultElevation = if (cutawayMode) 0.dp else 1.dp),
                shape = if (cutawayMode) RectangleShape else MaterialTheme.shapes.medium,
                border = settingsCardBorder,
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text("服务器连接", style = MaterialTheme.typography.titleMedium)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        when {
                            checking -> {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(16.dp),
                                    strokeWidth = 2.dp,
                                )
                                Spacer(Modifier.size(8.dp))
                                Text(
                                    "正在检查连接…",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }

                            checkError != null -> {
                                Icon(
                                    Icons.Filled.ErrorOutline,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.error,
                                    modifier = Modifier.size(18.dp),
                                )
                                Spacer(Modifier.size(8.dp))
                                Text(
                                    checkError.orEmpty(),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.error,
                                )
                            }

                            else -> {
                                Icon(
                                    Icons.Filled.CheckCircle,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(18.dp),
                                )
                                Spacer(Modifier.size(8.dp))
                                Text(
                                    "连接正常",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.primary,
                                )
                            }
                        }
                    }
                    HorizontalDivider()
                    InfoRow("服务", "聆序同步服务", cutawayMode)
                    InfoRow("设备", container.settings.deviceName.ifBlank { me?.name ?: "未命名" }, cutawayMode)
                    InfoRow("设备 ID", container.settings.deviceId, cutawayMode)
                    InfoRow("角色", roleLabel(me?.role ?: "phone"), cutawayMode)
                    if (compactControls) {
                        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(
                                onClick = { reloadKey += 1 },
                                enabled = !checking,
                                modifier = Modifier.fillMaxWidth(),
                                shape = if (cutawayMode) RectangleShape else ButtonDefaults.shape,
                            ) { Text("测试连接") }
                            OutlinedButton(
                                onClick = { showServerClock = true },
                                modifier = Modifier.fillMaxWidth(),
                                shape = if (cutawayMode) RectangleShape else ButtonDefaults.shape,
                            ) { Text("时间测量") }
                        }
                    } else {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(
                                onClick = { reloadKey += 1 },
                                enabled = !checking,
                                shape = if (cutawayMode) RectangleShape else ButtonDefaults.shape,
                            ) { Text("测试连接") }
                            OutlinedButton(
                                onClick = { showServerClock = true },
                                shape = if (cutawayMode) RectangleShape else ButtonDefaults.shape,
                            ) { Text("时间测量") }
                        }
                    }
                }
            }
        }

        item {
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                elevation = CardDefaults.cardElevation(defaultElevation = if (cutawayMode) 0.dp else 1.dp),
                shape = if (cutawayMode) RectangleShape else MaterialTheme.shapes.medium,
                border = settingsCardBorder,
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text("应用更新", style = MaterialTheme.typography.titleMedium)
                    InfoRow(
                        "当前版本",
                        "${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})",
                        cutawayMode,
                    )
                    val release = updateState.release
                    when {
                        updateState.downloading -> {
                            Text(
                                "正在下载 ${(updateState.progress * 100).toInt()}%",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            LinearProgressIndicator(
                                progress = { updateState.progress },
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }

                        updateState.apk != null -> {
                            Text(
                                "版本 ${release?.versionName.orEmpty()} 已下载，可以安装。",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Button(
                                onClick = { installNotice = container.updates.install() },
                                shape = if (cutawayMode) RectangleShape else ButtonDefaults.shape,
                            ) {
                                Text("安装更新")
                            }
                        }

                        release != null -> {
                            Text(
                                "发现新版本 ${release.versionName} (${release.versionCode})",
                                style = MaterialTheme.typography.bodyMedium,
                            )
                            if (release.changelog.isNotBlank()) {
                                Text(
                                    release.changelog,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            OutlinedButton(
                                enabled = !updateState.checking,
                                onClick = {
                                    installNotice = null
                                    container.updates.startDownload()
                                },
                                shape = if (cutawayMode) RectangleShape else ButtonDefaults.shape,
                            ) {
                                Text("下载更新")
                            }
                        }

                        else -> {
                            Text(
                                when {
                                    updateState.checking -> "正在检查更新…"
                                    updateState.checked -> "已是最新版本"
                                    else -> "启动时会自动检查更新"
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    updateState.error?.let {
                        Text(
                            it,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                    installNotice?.let {
                        Text(
                            it,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(
                            enabled = !updateState.checking && !updateState.downloading,
                            onClick = {
                                installNotice = null
                                scope.launch { container.updates.check() }
                            },
                            shape = if (cutawayMode) RectangleShape else ButtonDefaults.shape,
                        ) {
                            Text("检查更新")
                        }
                    }
                }
            }
        }

        item {
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                elevation = CardDefaults.cardElevation(defaultElevation = if (cutawayMode) 0.dp else 1.dp),
                shape = if (cutawayMode) RectangleShape else MaterialTheme.shapes.medium,
                border = settingsCardBorder,
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text("每日简报", style = MaterialTheme.typography.titleMedium)
                            Text(
                                "AI 每天汇总重要新闻并推送简报；到达时间受系统省电策略影响，可能略有延迟。",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Switch(
                            checked = briefingEnabled,
                            onCheckedChange = { enabled ->
                                briefingEnabled = enabled
                                container.settings.briefingEnabled = enabled
                                if (enabled) DailyBriefingScheduler.schedule(context, briefingTime)
                                else DailyBriefingScheduler.cancel(context)
                            },
                        )
                    }
                    if (briefingEnabled) {
                        OutlinedButton(
                            onClick = { showBriefingTime = true },
                            shape = if (cutawayMode) RectangleShape else ButtonDefaults.shape,
                        ) { Text("推送时间 ${formatBriefingTimeLabel(briefingTime)}") }
                    } else {
                        Text(
                            "简报推送已关闭，仍可在“我的 → 每日简报”手动查看。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }

        item {
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                elevation = CardDefaults.cardElevation(defaultElevation = if (cutawayMode) 0.dp else 1.dp),
                shape = if (cutawayMode) RectangleShape else MaterialTheme.shapes.medium,
                border = settingsCardBorder,
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text("聊天待办", style = MaterialTheme.typography.titleMedium)
                    Text(
                        "从微信/企业微信通知或手动转发中提取待办；白名单、采集状态和诊断都在这里。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (compactControls) {
                        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(
                                onClick = onOpenCapture,
                                modifier = Modifier.fillMaxWidth(),
                                shape = if (cutawayMode) RectangleShape else ButtonDefaults.shape,
                            ) { Text("采集设置") }
                            OutlinedButton(
                                onClick = onOpenDiagnostics,
                                modifier = Modifier.fillMaxWidth(),
                                shape = if (cutawayMode) RectangleShape else ButtonDefaults.shape,
                            ) { Text("采集诊断") }
                        }
                    } else {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(
                                onClick = onOpenCapture,
                                shape = if (cutawayMode) RectangleShape else ButtonDefaults.shape,
                            ) { Text("采集设置") }
                            OutlinedButton(
                                onClick = onOpenDiagnostics,
                                shape = if (cutawayMode) RectangleShape else ButtonDefaults.shape,
                            ) { Text("采集诊断") }
                        }
                    }
                }
            }
        }

        item {
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                elevation = CardDefaults.cardElevation(defaultElevation = if (cutawayMode) 0.dp else 1.dp),
                shape = if (cutawayMode) RectangleShape else MaterialTheme.shapes.medium,
                border = settingsCardBorder,
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text("工作方式", style = MaterialTheme.typography.titleMedium)
                    Text(
                        "录音上传后可查看处理进度。自动转写和总结取决于服务器是否启用处理服务；网页生成的总结需核对后导入。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        "服务器按当前容量和保留设置保存资料，音频可能到期或因容量限制清理。重要资料请及时另存。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        "首次登录需要联网；登录后可离线录音、查看缓存笔记与管理本地待办。联网后应用会继续补同步。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }

        item {
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                elevation = CardDefaults.cardElevation(defaultElevation = if (cutawayMode) 0.dp else 1.dp),
                shape = if (cutawayMode) RectangleShape else MaterialTheme.shapes.medium,
                border = settingsCardBorder,
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text("账号连接", style = MaterialTheme.typography.titleMedium)
                    Text(
                        "断开后需要使用原账号重新登录。本机录音、缓存和待同步数据会保留，其他账号无法接管。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    OutlinedButton(
                        onClick = { confirmUnpair = true },
                        shape = if (cutawayMode) RectangleShape else ButtonDefaults.shape,
                    ) {
                        Text("断开账号连接", color = MaterialTheme.colorScheme.error)
                    }
                }
            }
        }

        item {
            Text(
                "${stringResource(R.string.app_name)} · Android ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 4.dp),
            )
        }
        }
    }

    if (showServerClock) {
        ServerClockDialog(container.settings, onDismiss = { showServerClock = false })
    }

    if (showBriefingTime) {
        AlertDialog(
            onDismissRequest = { showBriefingTime = false },
            shape = if (cutawayMode) RectangleShape else MaterialTheme.shapes.extraLarge,
            title = { Text("选择每日简报推送时间") },
            text = {
                Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState())) {
                    (0 until 48).forEach { slot ->
                        val minutes = slot * 30
                        val selected = minutes == briefingTime
                        TextButton(
                            onClick = {
                                briefingTime = minutes
                                container.settings.briefingTimeMinutes = minutes
                                if (container.settings.briefingEnabled) {
                                    DailyBriefingScheduler.schedule(context, minutes)
                                }
                                showBriefingTime = false
                            },
                            modifier = Modifier.fillMaxWidth(),
                        ) { Text((if (selected) "✓ " else "") + formatBriefingTimeLabel(minutes)) }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { showBriefingTime = false }) { Text("取消") } },
        )
    }

    if (confirmUnpair) {
        AlertDialog(
            onDismissRequest = { confirmUnpair = false },
            shape = if (cutawayMode) RectangleShape else MaterialTheme.shapes.extraLarge,
            title = { Text("断开账号连接？") },
            text = {
                Text("断开后需要使用原账号重新登录才能继续使用。本机录音、笔记缓存和待同步待办仍保留，重新登录后继续同步。")
            },
            confirmButton = {
                TextButton(onClick = {
                    confirmUnpair = false
                    container.settings.clearPairing()
                    onUnpaired()
                }) {
                    Text("断开连接", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmUnpair = false }) { Text("取消") }
            },
        )
    }
}

@Composable
private fun UiStyleChoice(
    label: String,
    hint: String,
    cutaway: Boolean,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val ink = MaterialTheme.colorScheme.onBackground
    Column(
        modifier.fillMaxWidth()
            .border(if (selected) 1.5.dp else 1.dp, ink.copy(alpha = if (selected) .9f else .55f), RectangleShape)
            .selectable(selected = selected, role = Role.RadioButton, onClick = onClick)
            .padding(horizontal = 9.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            Canvas(Modifier.size(width = 76.dp, height = 42.dp)) {
                if (cutaway) {
                    val center = Offset(size.width * .42f, size.height * .5f)
                    listOf(.43f, .31f, .19f, .08f).forEachIndexed { index, radius ->
                        drawCircle(ink.copy(alpha = if (index == 0) .8f else .5f), size.minDimension * radius, center,
                            style = Stroke(if (index == 0) 1.5.dp.toPx() else 1.dp.toPx()))
                    }
                    CutawayPalette.Spectrum.take(4).forEachIndexed { index, color ->
                        drawRect(color, Offset(size.width * (.69f + index * .075f), size.height * .69f),
                            Size(size.width * .07f, size.height * .31f))
                    }
                } else {
                    drawRoundRect(ink.copy(alpha = .24f), Offset(size.width * .10f, size.height * .12f),
                        Size(size.width * .68f, size.height * .60f), androidx.compose.ui.geometry.CornerRadius(5.dp.toPx()))
                    drawRoundRect(ink.copy(alpha = .74f), Offset(size.width * .23f, size.height * .31f),
                        Size(size.width * .68f, size.height * .60f), androidx.compose.ui.geometry.CornerRadius(5.dp.toPx()))
                }
            }
            Text(
                label,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
            )
            Text(
                hint,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (selected) CutawaySpectrum(Modifier.fillMaxWidth().height(3.dp))
    }
}

@Composable
private fun InfoRow(label: String, value: String, cutawayMode: Boolean = false) {
    if (cutawayMode) {
        Column(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(1.dp)) {
            Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(value.ifBlank { "—" }, style = MaterialTheme.typography.bodyMedium)
        }
    } else {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(label, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(
                value.ifBlank { "—" },
                style = MaterialTheme.typography.bodySmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(start = 16.dp),
            )
        }
    }
}

@Composable
private fun CutawaySettingsMasthead(onBack: (() -> Unit)?) {
    val dark = androidx.compose.foundation.isSystemInDarkTheme()
    Row(
        modifier = Modifier.fillMaxWidth().heightIn(min = 80.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        if (onBack != null) {
            IconButton(onClick = onBack, modifier = Modifier.size(48.dp)) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, "返回")
            }
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
            CutawayCaption("界面 / 05", color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text("设置", style = MaterialTheme.typography.headlineLarge)
            CutawayCaption("样式 / 连接", color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        CutawayIris(Modifier.size(66.dp), active = true, dark = dark, progress = .58f)
    }
}

private fun roleLabel(role: String): String = when (role) {
    "phone" -> "手机"
    "pc" -> "电脑"
    else -> role
}
