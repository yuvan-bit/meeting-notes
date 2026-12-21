package com.meetingnotes.app.ui

import com.meetingnotes.app.ui.theme.AdaptiveShape

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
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
import com.meetingnotes.app.data.ApiClient
import com.meetingnotes.app.data.ApiException
import com.meetingnotes.app.data.ProcessingStatus
import com.meetingnotes.app.data.presentation
import com.meetingnotes.app.data.processingRequestError
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/** Fetch only this recording on open or explicit refresh; never poll the list. */
@Composable
fun ProcessingDialog(
    api: ApiClient,
    recordingId: String,
    title: String,
    onDismiss: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    var status by remember(api, recordingId) { mutableStateOf<ProcessingStatus?>(null) }
    var busy by remember(api, recordingId) { mutableStateOf(true) }
    var fresh by remember(api, recordingId) { mutableStateOf(false) }
    var error by remember(api, recordingId) { mutableStateOf<String?>(null) }
    var notice by remember(api, recordingId) { mutableStateOf<String?>(null) }
    var confirmCancel by remember(api, recordingId) { mutableStateOf(false) }
    var confirmRetry by remember(api, recordingId) { mutableStateOf(false) }

    suspend fun readStatus() {
        val result = api.processingStatus(recordingId)
        // A bad response must not enable operations on a different recording.
        check(result.recordingId == recordingId)
        status = result
        fresh = true
    }

    fun request(action: String? = null) {
        if (busy) return
        busy = true
        fresh = false
        error = null
        notice = null
        scope.launch {
            try {
                when (action) {
                    "cancel" -> {
                        api.cancelProcessing(recordingId)
                        notice = "已提交取消请求，请以最新状态为准。"
                    }
                    "retry" -> {
                        api.retryProcessing(recordingId)
                        notice = "已重新安排失败阶段，请稍后刷新。"
                    }
                }
                readStatus()
            } catch (e: CancellationException) {
                throw e
            } catch (e: ApiException) {
                error = processingRequestError(e.statusCode)
            } catch (_: Exception) {
                error = processingRequestError(0)
            } finally {
                busy = false
            }
        }
    }

    LaunchedEffect(api, recordingId) {
        busy = true
        fresh = false
        error = null
        try {
            readStatus()
        } catch (e: CancellationException) {
            throw e
        } catch (e: ApiException) {
            error = processingRequestError(e.statusCode)
        } catch (_: Exception) {
            error = processingRequestError(0)
        } finally {
            busy = false
        }
    }

    val view = status?.presentation()
    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        properties = DialogProperties(dismissOnBackPress = !busy, dismissOnClickOutside = !busy),
        title = { Text("处理详情") },
        text = {
            Column(
                Modifier.fillMaxWidth().heightIn(max = 440.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(title, style = MaterialTheme.typography.titleSmall)
                if (busy) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                        Text("正在读取处理状态…", style = MaterialTheme.typography.bodySmall)
                    }
                }
                if (view != null) {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(view.statusLabel, style = MaterialTheme.typography.titleMedium)
                        Text(view.detail, style = MaterialTheme.typography.bodySmall)
                        if (!fresh && !busy) {
                            Text(
                                "以上为上次查询结果，请刷新后再操作。",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    view.stages.forEach { stage ->
                        Surface(
                            modifier = Modifier.fillMaxWidth(),
                            shape = AdaptiveShape(RoundedCornerShape(12.dp)),
                            color = MaterialTheme.colorScheme.surfaceVariant,
                        ) {
                            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                    Text(stage.label, style = MaterialTheme.typography.labelLarge)
                                    Text(
                                        stage.statusLabel,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = if (stage.failed) MaterialTheme.colorScheme.error
                                        else MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                stage.detail?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                            }
                        }
                    }
                }
                notice?.let {
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = AdaptiveShape(RoundedCornerShape(14.dp)),
                        color = MaterialTheme.colorScheme.primaryContainer,
                    ) {
                        Text(it, modifier = Modifier.padding(12.dp), style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onPrimaryContainer)
                    }
                }
                error?.let {
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = AdaptiveShape(RoundedCornerShape(14.dp)),
                        color = MaterialTheme.colorScheme.errorContainer,
                    ) {
                        Text(it, modifier = Modifier.padding(12.dp), style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onErrorContainer)
                    }
                }
                if (view?.canRetry == true) {
                    TextButton(onClick = { confirmRetry = true }, enabled = !busy && fresh) {
                        Text("重试失败阶段")
                    }
                }
                if (view?.canCancel == true) {
                    TextButton(onClick = { confirmCancel = true }, enabled = !busy && fresh) {
                        Text("取消处理", color = if (!busy && fresh) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss, enabled = !busy) { Text("关闭") } },
        dismissButton = { TextButton(onClick = { request() }, enabled = !busy) { Text("刷新") } },
    )

    if (confirmRetry) {
        AlertDialog(
            onDismissRequest = { if (!busy) confirmRetry = false },
            title = { Text("重新安排失败阶段？") },
            text = { Text("已有可恢复的请求会继续查询；重新提交会产生新的服务用量，可能计费。已完成的转写和已有笔记会保留。") },
            confirmButton = {
                TextButton(onClick = { confirmRetry = false; request("retry") }, enabled = !busy && fresh) { Text("确认安排") }
            },
            dismissButton = { TextButton(onClick = { confirmRetry = false }, enabled = !busy) { Text("返回") } },
        )
    }

    if (confirmCancel) {
        AlertDialog(
            onDismissRequest = { if (!busy) confirmCancel = false },
            title = { Text("取消此录音的处理？") },
            text = {
                Text("取消后不再安排后续转写和总结，不会删除已上传音频或已有笔记。外部服务已接收的请求可能仍会运行。")
            },
            confirmButton = {
                TextButton(
                    onClick = { confirmCancel = false; request("cancel") },
                    enabled = !busy && fresh,
                ) { Text("确认取消处理", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { confirmCancel = false }, enabled = !busy) { Text("继续等待") }
            },
        )
    }
}
