package com.meetingnotes.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import com.meetingnotes.app.BuildConfig
import com.meetingnotes.app.data.AppRelease
import com.meetingnotes.app.update.UpdateState
import com.meetingnotes.app.util.formatBytes
import com.meetingnotes.app.ui.theme.AdaptiveShape
import androidx.compose.foundation.shape.RoundedCornerShape

/** Startup update prompt whose primary action downloads and installs in place. */
@Composable
fun AppUpdateDialog(
    release: AppRelease,
    state: UpdateState,
    onDismiss: () -> Unit,
    onUpdate: () -> Unit,
    onInstall: () -> String?,
) {
    var installNotice by remember(release.versionCode) { mutableStateOf<String?>(null) }
    val downloading = state.downloading
    val ready = state.apk != null

    AlertDialog(
        onDismissRequest = { if (!downloading) onDismiss() },
        properties = DialogProperties(
            dismissOnBackPress = !downloading,
            dismissOnClickOutside = !downloading,
        ),
        title = { Text("发现新版本 ${release.versionName}") },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (release.changelog.isNotBlank()) {
                    Surface(
                        shape = AdaptiveShape(RoundedCornerShape(14.dp)),
                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
                    ) {
                        Text(
                            release.changelog,
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                    }
                }
                Text(
                    "当前版本 ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE}) · 安装包 ${formatBytes(release.sizeBytes)}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                when {
                    downloading -> {
                        val percent = (state.progress * 100).toInt().coerceIn(0, 100)
                        Text(
                            "正在下载更新 $percent%",
                            style = MaterialTheme.typography.bodyMedium,
                        )
                        LinearProgressIndicator(
                            progress = { state.progress.coerceIn(0f, 1f) },
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Text(
                            "下载期间请保持应用在前台；完成后会校验安装包。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    ready -> {
                        Text(
                            "安装包已下载并通过校验，可以安装。",
                            style = MaterialTheme.typography.bodyMedium,
                        )
                        Text(
                            "安装时如系统提示，请允许本应用安装未知应用；安装完成后重新打开即可。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    else -> {
                        Text(
                            "点击“立即更新”下载新版本，下载完成后在这里继续安装。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                state.error?.let { message ->
                    Surface(
                        shape = AdaptiveShape(RoundedCornerShape(14.dp)),
                        color = MaterialTheme.colorScheme.errorContainer,
                    ) {
                        Text(
                            message,
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onErrorContainer,
                        )
                    }
                }
                installNotice?.takeIf { it.isNotBlank() }?.let { message ->
                    Text(
                        message,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        },
        confirmButton = {
            when {
                downloading -> Button(onClick = {}, enabled = false) { Text("下载中…") }
                ready -> Button(onClick = {
                    val notice = onInstall()
                    installNotice = notice ?: "已打开系统安装界面，请按提示完成安装。"
                }) { Text("安装更新") }
                else -> Button(onClick = {
                    installNotice = null
                    onUpdate()
                }) { Text(if (state.error != null) "重试下载" else "立即更新") }
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, enabled = !downloading) { Text("稍后") }
        },
    )
}
