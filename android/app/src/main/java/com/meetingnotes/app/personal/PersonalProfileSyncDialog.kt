package com.meetingnotes.app.personal

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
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
import androidx.compose.ui.window.DialogProperties
import com.meetingnotes.app.data.PersonalSyncTransportException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun PersonalProfileSyncDialog(
    controllerFactory: () -> PersonalProfileSyncController,
    onClose: () -> Unit,
    onApplied: (PersonalProfileView) -> Unit,
) {
    val scope = rememberCoroutineScope()
    var prepared by remember { mutableStateOf<PersonalProfileSyncPrepared?>(null) }
    var choices by remember { mutableStateOf<Map<String, PersonalProfileMergeChoice>>(emptyMap()) }
    var busy by remember { mutableStateOf(false) }
    var completed by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf("打开此窗口不会联网。读取、完整预览和确认同步均由你手动发起。") }
    var error by remember { mutableStateOf("") }

    fun readRemote() {
        if (busy) return
        busy = true
        error = ""
        status = "正在读取服务器档案与已确认的同步请求…"
        scope.launch {
            try {
                val value = withContext(Dispatchers.IO) { controllerFactory().prepare() }
                prepared = value
                choices = emptyMap()
                status = if (value.conflictPending) {
                    "发现此前提交时的并发变化。请查看两侧完整历史并逐组选择后再确认。"
                } else {
                    "服务器读取完成。下方显示本机和服务器的完整历史。"
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                prepared = null
                error = when (failure) {
                    is PersonalProfileSyncException -> failure.message.orEmpty()
                    is PersonalProfileSessionChangedException,
                    is PersonalSyncTransportException -> failure.message.orEmpty()
                    else -> "无法安全准备档案预览。原档案和已保存的同步请求均予保留。"
                }
                status = "读取未完成"
            } finally {
                busy = false
            }
        }
    }

    val mergeResult = prepared?.let { snapshot ->
        runCatching { resolvePersonalProfileMerge(snapshot.preview, choices) }.getOrNull()
    }

    fun confirmMerge() {
        val snapshot = prepared ?: return
        if (busy || mergeResult?.history == null) return
        busy = true
        error = ""
        status = "正在保存已确认历史并处理手动同步请求…"
        scope.launch {
            try {
                val result = withContext(Dispatchers.IO) {
                    controllerFactory().confirm(snapshot, choices)
                }
                completed = true
                onApplied(result.savedView)
                status = when {
                    !result.outboxSaved -> "服务器历史已采用并保存到本机。没有新增服务器写入。"
                    result.result?.status == "ok" -> "完整历史已保存到本机并同步完成。"
                    result.result?.status == "conflict" -> "本机历史和待处理请求已保存。服务器在提交时发生变化，请重新读取并预览冲突。"
                    result.result?.status == "needs_review" -> "本机历史和同步请求已保存，但服务器拒绝了请求。请重新读取并核对完整历史。"
                    else -> "本机历史和持久同步请求已保存。服务器暂未确认，之后可再次手动同步。"
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                error = when (failure) {
                    is PersonalProfileSyncException -> failure.message.orEmpty()
                    is PersonalProfileSessionChangedException,
                    is PersonalSyncTransportException,
                    is PersonalProfileGenerationMismatchException -> failure.message.orEmpty()
                    else -> "无法确认本机保存或同步队列状态。请关闭此窗口后重新进入核对。"
                }
                status = "确认未完成"
            } finally {
                busy = false
            }
        }
    }

    AlertDialog(
        onDismissRequest = { if (!busy) onClose() },
        properties = DialogProperties(dismissOnBackPress = !busy, dismissOnClickOutside = !busy),
        title = { Text("手动同步本人档案") },
        text = {
            Column(
                Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                Text(status, style = MaterialTheme.typography.bodySmall)
                if (error.isNotEmpty()) Text(error, color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodySmall)
                prepared?.let { snapshot ->
                    HorizontalDivider()
                    Text("档案稳定 ID ${snapshot.preview.canonicalProfileId}",
                        style = MaterialTheme.typography.bodySmall)
                    Text("首次同步时，各设备会从服务器账号归属生成相同 ID。已有服务器档案时沿用服务器当前 ID。",
                        style = MaterialTheme.typography.bodySmall)

                    HorizontalDivider()
                    Text("本机完整历史", style = MaterialTheme.typography.titleSmall)
                    snapshot.preview.localHistory?.let { ProfileHistory(it) }
                        ?: Text("本机当前没有档案历史。", style = MaterialTheme.typography.bodySmall)

                    HorizontalDivider()
                    Text("服务器完整历史", style = MaterialTheme.typography.titleSmall)
                    when {
                        snapshot.remoteHistory != null -> ProfileHistory(snapshot.remoteHistory)
                        snapshot.remoteItem?.deletedAt != null -> Text(
                            "服务器上的同一档案 ID 已有删除标记。确认后恢复会创建一条新的、明确确认的请求。",
                            style = MaterialTheme.typography.bodySmall,
                        )
                        else -> Text("服务器当前没有全局本人档案。", style = MaterialTheme.typography.bodySmall)
                    }

                    if (snapshot.preview.conflicts.isNotEmpty()) {
                        HorizontalDivider()
                        Text("需要逐组选择的重叠历史", style = MaterialTheme.typography.titleSmall)
                        snapshot.preview.conflicts.forEach { conflict ->
                            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text("涉及范围 ${conflict.scopes.joinToString("、")}",
                                    style = MaterialTheme.typography.bodyMedium)
                                Text("本机版本 ${conflict.localVersionIds.ifEmpty { listOf("无") }.joinToString("、")}",
                                    style = MaterialTheme.typography.bodySmall)
                                Text("服务器版本 ${conflict.remoteVersionIds.ifEmpty { listOf("无") }.joinToString("、")}",
                                    style = MaterialTheme.typography.bodySmall)
                                Row {
                                    RadioButton(
                                        selected = choices[conflict.id] == PersonalProfileMergeChoice.LOCAL,
                                        onClick = {
                                            choices = choices + (conflict.id to PersonalProfileMergeChoice.LOCAL)
                                        },
                                        enabled = !busy,
                                    )
                                    TextButton(enabled = !busy, onClick = {
                                        choices = choices + (conflict.id to PersonalProfileMergeChoice.LOCAL)
                                    }) { Text("这组保留本机") }
                                }
                                Row {
                                    RadioButton(
                                        selected = choices[conflict.id] == PersonalProfileMergeChoice.REMOTE,
                                        onClick = {
                                            choices = choices + (conflict.id to PersonalProfileMergeChoice.REMOTE)
                                        },
                                        enabled = !busy,
                                    )
                                    TextButton(enabled = !busy, onClick = {
                                        choices = choices + (conflict.id to PersonalProfileMergeChoice.REMOTE)
                                    }) { Text("这组保留服务器") }
                                }
                                HorizontalDivider()
                            }
                        }
                    }

                    val mergedHistory = mergeResult?.history
                    when {
                        mergeResult == null -> Text("无法生成完整历史候选，请关闭后重新读取。",
                            color = MaterialTheme.colorScheme.error)
                        mergeResult.unresolvedConflictIds.isNotEmpty() -> Text(
                            "仍有 ${mergeResult.unresolvedConflictIds.size} 组冲突未选择。",
                            color = MaterialTheme.colorScheme.error,
                        )
                        mergedHistory == null -> Text("两边均没有档案，确认时不会新建或删除服务器对象。",
                            style = MaterialTheme.typography.bodySmall)
                        else -> {
                            HorizontalDivider()
                            Text("确认后将保存的完整历史", style = MaterialTheme.typography.titleSmall)
                            ProfileHistory(mergedHistory)
                            Text("确认后先保存本机档案，再写入持久 outbox，然后尝试提交。暂时失败会保留请求供下次手动继续。",
                                style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = !busy && !completed && (prepared == null ||
                    mergeResult?.let { it.unresolvedConflictIds.isEmpty() } == true),
                onClick = if (prepared == null) ::readRemote else ::confirmMerge,
            ) { Text(when {
                completed -> "已完成"
                prepared == null -> "读取服务器并预览"
                else -> "确认完整历史并同步"
            }) }
        },
        dismissButton = { TextButton(enabled = !busy, onClick = onClose) { Text("关闭") } },
    )
}
