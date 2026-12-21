package com.meetingnotes.app.ui

import android.content.Intent
import android.provider.Settings
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.meetingnotes.app.MeetingApp
import com.meetingnotes.app.capture.CaptureUploadScheduler
import com.meetingnotes.app.capture.ChatHealthReporter
import com.meetingnotes.app.notify.DailyDigestScheduler
import com.meetingnotes.app.sync.TodoSyncScheduler
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun CaptureSettingsScreen(
    onBack: () -> Unit,
    onOpenDiagnostics: () -> Unit,
) {
    val context = LocalContext.current
    val container = (context.applicationContext as MeetingApp).container
    val scope = rememberCoroutineScope()
    val sources by container.chatSources.items.collectAsState()
    val todoStorageIssue by container.todoStore.storageIssue.collectAsState()
    val buffer = container.captureBuffer.state.collectAsState()

    var captureEnabled by remember { mutableStateOf(container.settings.chatCaptureEnabled) }
    var digestEnabled by remember { mutableStateOf(container.settings.digestEnabled) }
    var showAdd by remember { mutableStateOf(false) }
    var newApp by remember { mutableStateOf("wechat") }
    var newTitle by remember { mutableStateOf("") }
    var confirmBufferClear by remember { mutableStateOf(false) }
    var confirmPurge by remember { mutableStateOf(false) }
    var confirmTodos by remember { mutableStateOf(false) }
    var dataActionBusy by remember { mutableStateOf(false) }
    var dataActionMessage by remember { mutableStateOf<String?>(null) }
    var dataActionFailed by remember { mutableStateOf(false) }

    fun performDataAction(successMessage: String, failureMessage: String, action: suspend () -> Unit) {
        if (dataActionBusy) return
        dataActionBusy = true
        dataActionMessage = null
        dataActionFailed = false
        scope.launch {
            try {
                action()
                dataActionMessage = successMessage
            } catch (failure: CancellationException) {
                throw failure
            } catch (_: Exception) {
                dataActionMessage = failureMessage
                dataActionFailed = true
            } finally {
                dataActionBusy = false
            }
        }
    }

    LaunchedEffect(Unit) {
        if (!container.settings.isPaired) return@LaunchedEffect
        runCatching { container.chatSources.sync(container.api) }
    }

    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        Column(
            modifier = Modifier
                .widthIn(max = 760.dp)
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
            }
            Column(verticalArrangement = Arrangement.spacedBy(1.dp)) {
                Text("消息筛选与提醒", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                Text("聊天待办采集", style = MaterialTheme.typography.titleLarge)
            }
        }

        CaptureHealthCard()
        todoStorageIssue?.let {
            Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer)) {
                Text(
                    it,
                    modifier = Modifier.fillMaxWidth().padding(14.dp),
                    color = MaterialTheme.colorScheme.onErrorContainer,
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
        }

        Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth().toggleable(
                        value = captureEnabled,
                        role = Role.Switch,
                        onValueChange = {
                            captureEnabled = it
                            container.settings.chatCaptureEnabled = it
                        },
                    ),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("采集开关", style = MaterialTheme.typography.titleMedium)
                        Text(
                            "只采集白名单会话的系统通知，含通知附带的授权期内前文。不打开微信，不自动回复。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Switch(
                        checked = captureEnabled,
                        onCheckedChange = null,
                    )
                }
                val access = ChatHealthReporter.isNotificationAccessEnabled(context)
                if (!access) {
                    OutlinedButton(onClick = {
                        context.startActivity(
                            Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)
                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        )
                    }) {
                        Text("打开通知使用权设置")
                    }
                }
                OutlinedButton(onClick = { onOpenDiagnostics() }) {
                    Text("打开采集诊断")
                }
                if (buffer.value.items.isNotEmpty()) {
                    Text(
                        "本机待上传 ${buffer.value.items.size} 条",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    OutlinedButton(onClick = {
                        CaptureUploadScheduler.enqueue(context)
                    }) {
                        Text("立即上传")
                    }
                }
                val uploadError = container.settings.lastChatUploadError
                if (uploadError.isNotBlank()) {
                    Text(
                        "上次上传失败：$uploadError",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }
        }

        Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("白名单会话", style = MaterialTheme.typography.titleMedium)
                    TextButton(onClick = { showAdd = true }) { Text("新增") }
                }
                if (sources.isEmpty()) {
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceVariant,
                        shape = MaterialTheme.shapes.medium,
                    ) {
                        Text(
                            "还没有白名单会话。点「新增」，填写与微信或企业微信通知一致的会话标题；未选会话不会保存正文。",
                            modifier = Modifier.fillMaxWidth().padding(14.dp),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                Text("手机收到消息就会先判断。设置每个会话里的身份，减少错认和漏报。", style = MaterialTheme.typography.bodySmall)
                sources.forEach { source ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(source.title, style = MaterialTheme.typography.bodyMedium)
                            Text(
                                if (source.app == "wechat") "微信" else "企业微信",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Text(
                            if (source.enabled) "已启用" else "已停用",
                            style = MaterialTheme.typography.labelSmall,
                            color = if (source.enabled) MaterialTheme.colorScheme.primary
                            else MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    if (source.enabled) IdentityEditor(source.app, source.title)
                    if (source != sources.last()) HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))
                }
            }
        }

        Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth().toggleable(
                        value = digestEnabled,
                        role = Role.Switch,
                        onValueChange = {
                            digestEnabled = it
                            container.settings.digestEnabled = it
                            if (it) DailyDigestScheduler.schedule(context)
                            else DailyDigestScheduler.cancel(context)
                        },
                    ),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("每日摘要", style = MaterialTheme.typography.titleMedium)
                        Text(
                            "每天 08:30 左右汇总逾期、今天和待定事项；系统省电可能延迟。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Switch(
                        checked = digestEnabled,
                        onCheckedChange = null,
                    )
                }
            }
        }

        Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text("数据管理", style = MaterialTheme.typography.titleMedium)
                Text(
                    "本机聊天原文最多缓存 24 小时。清除会删除尚未上传的消息正文；已生成待办和服务器记录不受影响。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                OutlinedButton(onClick = { confirmBufferClear = true }, enabled = !dataActionBusy) {
                    Text("清除本机聊天缓冲")
                }
                OutlinedButton(onClick = { confirmPurge = true }, enabled = !dataActionBusy) {
                    Text("清除服务器聊天数据", color = MaterialTheme.colorScheme.error)
                }
                OutlinedButton(onClick = { confirmTodos = true }, enabled = !dataActionBusy) {
                    Text("删除全部待办", color = MaterialTheme.colorScheme.error)
                }
                if (dataActionBusy) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        CircularProgressIndicator(strokeWidth = 2.dp)
                        Text("正在处理…", style = MaterialTheme.typography.bodySmall)
                    }
                }
                dataActionMessage?.let {
                    Text(
                        it,
                        style = MaterialTheme.typography.bodySmall,
                        color = if (dataActionFailed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
                    )
                }
            }
        }
        }
    }

    if (showAdd) {
        AlertDialog(
            onDismissRequest = { showAdd = false },
            title = { Text("新增白名单会话") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(
                            selected = newApp == "wechat",
                            onClick = { newApp = "wechat" },
                            label = { Text("微信") },
                        )
                        FilterChip(
                            selected = newApp == "wecom",
                            onClick = { newApp = "wecom" },
                            label = { Text("企业微信") },
                        )
                    }
                    OutlinedTextField(
                        value = newTitle,
                        onValueChange = { newTitle = it.take(200) },
                        label = { Text("会话标题（与通知标题一致）") },
                        singleLine = true,
                    )
                }
            },
            confirmButton = {
                TextButton(
                    enabled = newTitle.isNotBlank(),
                    onClick = {
                        val title = newTitle
                        showAdd = false
                        newTitle = ""
                        container.chatSources.addLocal(newApp, title)
                        scope.launch {
                            runCatching { container.chatSources.addRemote(container.api, newApp, title) }
                        }
                    },
                ) { Text("加入") }
            },
            dismissButton = {
                TextButton(onClick = { showAdd = false }) { Text("取消") }
            },
        )
    }

    if (confirmBufferClear) {
        AlertDialog(
            onDismissRequest = { confirmBufferClear = false },
            title = { Text("清除本机聊天缓冲？") },
            text = { Text("会删除尚未上传的消息正文和本机去重记录，清除后无法由本机补传。已生成待办和服务器数据不会删除。") },
            confirmButton = {
                TextButton(
                    enabled = !dataActionBusy,
                    onClick = {
                        confirmBufferClear = false
                        performDataAction(
                            "本机聊天缓冲已清除。",
                            "本机缓冲未能清除，请稍后重试。",
                        ) {
                            val cleared = withContext(Dispatchers.IO) { container.captureBuffer.clear() }
                            check(cleared)
                        }
                    },
                ) { Text("清除本机缓冲", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { confirmBufferClear = false }) { Text("保留消息") }
            },
        )
    }

    if (confirmPurge) {
        AlertDialog(
            onDismissRequest = { confirmPurge = false },
            title = { Text("清除服务器聊天数据？") },
            text = { Text("会删除本设备上传的聊天原文和批次，保留已生成的待办。") },
            confirmButton = {
                TextButton(enabled = !dataActionBusy, onClick = {
                    confirmPurge = false
                    performDataAction(
                        "服务器聊天原文和批次已清除，已生成待办保留。",
                        "未收到服务器完成确认。请刷新后核对，再决定是否重试。",
                    ) { container.api.purgeChatData() }
                }) { Text("清除", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { confirmPurge = false }) { Text("取消") }
            },
        )
    }

    if (confirmTodos) {
        AlertDialog(
            onDismissRequest = { confirmTodos = false },
            title = { Text("删除全部待办？") },
            text = { Text("会同步软删除服务器上的全部待办。") },
            confirmButton = {
                TextButton(enabled = !dataActionBusy, onClick = {
                    confirmTodos = false
                    performDataAction(
                        "服务器已软删除全部待办，本机列表已清空。",
                        "没有完成删除确认。请刷新待办，核对本机和服务器状态后再重试。",
                    ) {
                        container.api.deleteAllTodos()
                        withContext(Dispatchers.IO) { container.todoStore.replaceAll(emptyList()) }
                        TodoSyncScheduler.enqueue(context)
                    }
                }) { Text("删除", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { confirmTodos = false }) { Text("取消") }
            },
        )
    }
}
