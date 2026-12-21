package com.meetingnotes.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.material3.SnackbarHostState
import com.meetingnotes.app.data.ApiClient
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
internal fun RecordingTaskBackfillCard(
    recordingId: String,
    api: ApiClient,
    snackbarHostState: SnackbarHostState,
) {
    val scope = rememberCoroutineScope()
    var showConfirmation by remember(recordingId) { mutableStateOf(false) }
    var running by remember(recordingId) { mutableStateOf(false) }

    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text("检查这条录音中的待办", style = MaterialTheme.typography.titleMedium)
            Text(
                "如果你后来补全了本人档案，可以重新检查这条录音。系统只读已保存的逐字稿，并只补充尚不存在的任务。",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Button(
                onClick = { showConfirmation = true },
                enabled = !running,
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
            ) {
                if (running) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(18.dp).padding(end = 2.dp),
                        color = MaterialTheme.colorScheme.onPrimary,
                        strokeWidth = 2.dp,
                    )
                }
                Text(if (running) "正在检查…" else "重新检查此录音任务")
            }
        }
    }

    if (showConfirmation) {
        AlertDialog(
            onDismissRequest = { if (!running) showConfirmation = false },
            title = { Text("重新检查这条录音？") },
            text = {
                Text(
                    "系统会根据服务器保存的逐字稿、本人档案和录音时间补充任务，不会把内容发送给外部 AI。已有任务不会被修改或重复创建；身份线索不足的内容可能只作为待确认建议。",
                    lineHeight = 22.sp,
                )
            },
            confirmButton = {
                TextButton(
                    enabled = !running,
                    onClick = {
                        if (running) return@TextButton
                        running = true
                        scope.launch {
                            try {
                                val result = api.backfillRecordingTasks(recordingId)
                                showConfirmation = false
                                val message = if (result.created == 0) {
                                    "检查完成，没有新增任务；已有任务保持不变。"
                                } else {
                                    "检查完成，新增 ${result.created} 条任务或待确认建议。"
                                }
                                snackbarHostState.showSnackbar(message)
                            } catch (error: Exception) {
                                if (error is CancellationException) throw error
                                snackbarHostState.showSnackbar(error.message ?: "检查未完成，请稍后重试。")
                            } finally {
                                running = false
                            }
                        }
                    },
                ) { Text("确认检查") }
            },
            dismissButton = {
                TextButton(enabled = !running, onClick = { showConfirmation = false }) { Text("取消") }
            },
        )
    }
}
