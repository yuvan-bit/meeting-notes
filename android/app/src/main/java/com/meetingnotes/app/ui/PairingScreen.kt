package com.meetingnotes.app.ui

import com.meetingnotes.app.ui.theme.AdaptiveShape

import android.os.Build
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.rememberCoroutineScope
import com.meetingnotes.app.BuildConfig
import kotlinx.coroutines.launch
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.meetingnotes.app.MeetingApp
import com.meetingnotes.app.R
import com.meetingnotes.app.data.NetworkPolicy
import com.meetingnotes.app.data.PairResponse
import com.meetingnotes.app.data.SettingsStore

@Composable
fun PairingScreen(
    initialServerUrl: String,
    onPaired: () -> Unit,
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val container = (context.applicationContext as MeetingApp).container
    var serverUrl by rememberSaveable { mutableStateOf(initialServerUrl.ifBlank { NetworkPolicy.configuredServerUrl }) }
    var advanced by rememberSaveable { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    var deviceName by rememberSaveable {
        mutableStateOf(Build.MODEL?.takeIf { it.isNotBlank() } ?: "我的手机")
    }
    var loading by remember { mutableStateOf(false) }
    var captureMode by rememberSaveable { mutableStateOf(false) }
    val insecureWarning = if (serverUrl.isBlank()) {
        null
    } else {
        NetworkPolicy.pairingWarning(SettingsStore.normalizeUrl(serverUrl))
    }

    fun finishPairing(result: PairResponse) {
        container.settings.savePairing(
            serverUrl = serverUrl,
            token = result.token,
            deviceId = result.deviceId,
            deviceName = deviceName,
            deviceKind = result.deviceKind,
            digestEnabled = result.digestEnabled,
            userId = result.userId,
        )
        if (captureMode) container.settings.chatCaptureEnabled = true
        // Re-authentication resumes retained work without requiring an app restart.
        container.recordings.items.value.filter { it.status != com.meetingnotes.app.data.LocalRecording.STATUS_UPLOADED }
            .forEach { com.meetingnotes.app.upload.UploadScheduler.enqueue(context, it.id, replace = true) }
        if (!BuildConfig.COURSE_UI_PREVIEW && !BuildConfig.PORTAL_UI_PREVIEW) {
            com.meetingnotes.app.sync.SemesterPublicationScheduler.schedule(context)
        }
        scope.launch {
            runCatching {
                val profile = container.api.getAccountProfile()
                container.settings.cacheAccountProfile(profile)
                container.accountIdentity.recordNickname(profile.nickname.orEmpty(), profile.updatedAt.orEmpty())
            }
        }
        onPaired()
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .windowInsetsPadding(WindowInsets.safeDrawing)
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 24.dp, vertical = 32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Spacer(Modifier.height(18.dp))
        BrandMark(Modifier.size(96.dp))
        Spacer(Modifier.height(20.dp))
        Text(
            stringResource(R.string.app_name),
            style = MaterialTheme.typography.headlineLarge,
        )
        Spacer(Modifier.height(6.dp))
        Text(
            stringResource(R.string.app_tagline),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(26.dp))

        Card(
            modifier = Modifier.widthIn(max = 560.dp).fillMaxWidth(),
            shape = AdaptiveShape(RoundedCornerShape(24.dp)),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
        ) {
            Column(
                modifier = Modifier.padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                Text("连接聆序", style = MaterialTheme.typography.titleLarge)
                Text(
                    "使用邮箱和密码登录，或填写管理员提供的邀请码注册。新账号必须持有效邀请码创建。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (serverUrl.isBlank()) {
                    Text("此安装包尚未配置服务入口，请联系管理员获取配置完成的版本。",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                }
                if (BuildConfig.DEBUG) TextButton(onClick = { advanced = !advanced }, enabled = !loading) {
                    Text(if (advanced) "收起开发连接选项" else "开发连接选项")
                }
                if (BuildConfig.DEBUG && advanced) {
                OutlinedTextField(
                    value = serverUrl,
                    onValueChange = { serverUrl = it },
                    label = { Text("服务器地址") },
                    placeholder = { Text("https://服务域名") },
                    singleLine = true,
                    enabled = !loading,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = deviceName,
                    onValueChange = { deviceName = it.take(40) },
                    label = { Text("设备名称") },
                    singleLine = true,
                    enabled = !loading,
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("作为采集节点", style = MaterialTheme.typography.bodyMedium)
                        Text(
                            "旧手机只负责采集聊天通知，不录音、不发摘要。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Switch(
                        checked = captureMode,
                        onCheckedChange = { captureMode = it },
                        enabled = !loading,
                    )
                }
                }
                if (insecureWarning != null) {
                    Card(
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.errorContainer
                        )
                    ) {
                        Text(
                            insecureWarning,
                            modifier = Modifier.padding(12.dp),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onErrorContainer,
                        )
                    }
                }
                AccountScreen(
                    api = container.api,
                    serverUrl = serverUrl,
                    deviceName = deviceName,
                    captureMode = captureMode,
                    busy = loading,
                    onBusyChange = { loading = it },
                    verifyOwner = { server, userId -> container.settings.requirePairingOwner(server, userId) },
                    onPaired = { finishPairing(it) },
                )
            }
        }

        Spacer(Modifier.height(20.dp))
        Text(
            "首次使用需要联网登录。成功登录后可离线录音、查看已缓存笔记和管理本地待办，联网后继续同步。每台手机绑定一个账号，重新登录仍保留原资料归属。",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 8.dp),
        )
    }
}
