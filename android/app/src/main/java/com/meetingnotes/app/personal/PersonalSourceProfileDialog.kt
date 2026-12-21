package com.meetingnotes.app.personal

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import com.meetingnotes.app.data.ApiClient
import com.meetingnotes.app.data.chat.ChatSourceItem
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.Instant

/** Local-only source override editor. A source must be picked by its existing server ID. */
@Composable
internal fun PersonalSourceProfileDialog(
    store: PersonalProfileStore,
    api: ApiClient,
    onClose: () -> Unit,
    onSaved: (PersonalProfileView) -> Unit,
) {
    val scope = rememberCoroutineScope()
    var view by remember(store) { mutableStateOf<PersonalProfileView?>(null) }
    var sources by remember(store) { mutableStateOf<List<ChatSourceItem>>(emptyList()) }
    var selected by remember(store) { mutableStateOf<ChatSourceItem?>(null) }
    var fields by remember(store) { mutableStateOf(PersonalSourceProfileFields()) }
    var globalFields by remember(store) { mutableStateOf(PersonalProfileFields()) }
    var preview by remember(store) { mutableStateOf<PersonalSourceProfileChangePreview?>(null) }
    var error by remember(store) { mutableStateOf("") }
    var busy by remember(store) { mutableStateOf(true) }
    var stopped by remember(store) { mutableStateOf(false) }

    fun stop(message: String) {
        error = message
        stopped = true
    }

    LaunchedEffect(store, api) {
        try {
            val loaded = withContext(Dispatchers.IO) { store.load() }
            val history = loaded.history ?: error("尚无全局档案")
            val at = Instant.now()
            require(resolvePersonalProfile(history, null, at) is PersonalProfileSelection.Resolved) {
                "当前时刻没有唯一有效的全局档案，请先返回核对。"
            }
            val remote = withContext(Dispatchers.IO) { api.listChatSources() }
                .filter { source ->
                    source.id.isNotBlank() && !source.id.startsWith("local_", ignoreCase = true) &&
                        runCatching { PersonalProfileValidation.requireSourceId(source.id) }.isSuccess
                }
                .distinctBy { it.id }
                .sortedWith(compareBy<ChatSourceItem>({ it.app.lowercase() }, { it.title.lowercase() }, { it.id }))
            view = loaded
            sources = remote
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) {
            stop("无法读取档案或服务器来源，请检查连接后关闭并重新进入。")
        } finally { busy = false }
    }

    fun startEditing(source: ChatSourceItem) {
        val history = view?.history ?: return
        val at = Instant.now()
        try {
            PersonalProfileValidation.requireSourceId(source.id)
            val selection = resolvePersonalProfile(history, source.id, at)
            require(selection is PersonalProfileSelection.Resolved) { "该来源的当前覆盖存在重叠，请先核对完整历史。" }
            val globalSelection = resolvePersonalProfile(history, null, at) as PersonalProfileSelection.Resolved
            globalFields = globalSelection.fields
            val active = selection.sourceVersionId?.let { id -> history.sourceVersions.single { it.versionId == id } }
            selected = source
            fields = active?.fields ?: PersonalSourceProfileFields()
            error = ""
        } catch (failure: Exception) { error = failure.message ?: "无法编辑该来源覆盖。" }
    }

    fun commit(candidate: PersonalProfileHistory) {
        val captured = view ?: return
        if (busy || stopped) return
        busy = true
        scope.launch {
            try {
                val saved = withContext(Dispatchers.IO) {
                    store.replaceConfirmed(captured, candidate, confirmed = true)
                }
                onSaved(saved)
                onClose()
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: PersonalProfileGenerationMismatchException) {
                stop("档案已变化，请关闭后重新进入核对。")
            } catch (failure: PersonalProfileOwnerMismatchException) {
                stop("账号归属已变化，原档案保持不变；请重新进入。")
            } catch (failure: PersonalProfileSessionChangedException) {
                stop("配对状态已变化，原档案保持不变；请重新进入。")
            } catch (failure: Exception) {
                stop("无法确认本机保存结果，档案会话已停用；请重启应用后核对。")
            } finally { busy = false }
        }
    }

    AlertDialog(
        onDismissRequest = { if (!busy) onClose() },
        properties = DialogProperties(dismissOnBackPress = !busy, dismissOnClickOutside = !busy),
        title = { Text("明确关联聊天来源") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                Text("只列出服务器已有的稳定来源。必须由你明确选择；不会按应用名、群标题或哈希自动关联。此操作仅保存本机档案，不会上传。",
                    style = MaterialTheme.typography.bodySmall)
                if (!busy && sources.isEmpty() && !stopped) {
                    Text("服务器没有可关联的稳定来源；本机临时来源不会用于覆盖。")
                }
                sources.forEach { source ->
                    OutlinedButton(
                        enabled = !busy && !stopped,
                        onClick = { startEditing(source) },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(Modifier.fillMaxWidth()) {
                            Text(source.title, style = MaterialTheme.typography.titleSmall)
                            Text("${source.app} · ${source.provider} · ${source.id}",
                                style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
                selected?.let { source ->
                    HorizontalDividerCompat()
                    Text("当前选择：${source.app} / ${source.title}")
                    Text("列表字段留空即明确清空；点“继承全局”才表示 null。课程引用保持只读；私聊/全员的 null 表示未设置且关闭。",
                        style = MaterialTheme.typography.bodySmall)
                    NullableProfileListField("姓名或昵称", fields.names, globalFields.names, enabled = !busy && !stopped) {
                        fields = fields.copy(names = it); error = ""
                    }
                    NullableProfileListField("班级", fields.classNames, globalFields.classNames, enabled = !busy && !stopped) {
                        fields = fields.copy(classNames = it); error = ""
                    }
                    NullableProfileListField("组别", fields.groups, globalFields.groups, enabled = !busy && !stopped) {
                        fields = fields.copy(groups = it); error = ""
                    }
                    NullableProfileListField("角色", fields.roles, globalFields.roles, enabled = !busy && !stopped) {
                        fields = fields.copy(roles = it); error = ""
                    }
                    ProfileValues("课程引用（保留当前值）", fields.courseIds)
                    TriStateProfileSwitch("私聊覆盖", fields.direct, !busy && !stopped) { fields = fields.copy(direct = it); error = "" }
                    TriStateProfileSwitch("全员覆盖", fields.everyone, !busy && !stopped) { fields = fields.copy(everyone = it); error = "" }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TextButton(enabled = !busy && !stopped, onClick = {
                            fields = PersonalSourceProfileFields(courseIds = fields.courseIds)
                            error = ""
                        }) { Text("重置可编辑覆盖") }
                        TextButton(enabled = !busy && !stopped, onClick = {
                            try {
                                preview = previewPersonalSourceProfileChange(
                                    history = requireNotNull(view?.history), sourceId = source.id,
                                    fields = fields, effectiveAt = Instant.now(),
                                )
                                error = ""
                            } catch (failure: IllegalArgumentException) {
                                error = failure.message ?: "请核对来源覆盖内容和有效期。"
                            }
                        }) { Text("完整预览…") }
                    }
                }
                if (error.isNotBlank()) Text(error, color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodySmall)
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(enabled = !busy, onClick = onClose) { Text(if (stopped) "关闭" else "完成") } },
    )

    preview?.let { change ->
        AlertDialog(
            onDismissRequest = { if (!busy) preview = null },
            properties = DialogProperties(dismissOnBackPress = !busy, dismissOnClickOutside = !busy),
            title = { Text("确认保存来源覆盖？") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("稳定来源 ID：${change.sourceId}")
                    Text("新版本自 UTC ${change.effectiveAt} 生效；历史消息仍按消息发生时间选择。")
                    change.closedVersion?.let {
                        Text("原来源版本 ${it.versionId} 的结束时刻将改为 ${it.effectiveUntil}。")
                    }
                    Text("请核对完整档案。所有未改动版本、其他来源和全局档案均原样保留。")
                    ProfileHistory(change.history)
                    Text("仅写入本机；不会上传档案或聊天内容。", style = MaterialTheme.typography.bodySmall)
                }
            },
            confirmButton = {
                TextButton(enabled = !busy && !stopped, onClick = { preview = null; commit(change.history) }) {
                    Text("确认并保存")
                }
            },
            dismissButton = { TextButton(enabled = !busy, onClick = { preview = null }) { Text("返回修改") } },
        )
    }
}

@Composable
private fun NullableProfileListField(
    label: String,
    value: List<String>?,
    globalValue: List<String>?,
    enabled: Boolean,
    onValueChange: (List<String>?) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        TextButton(enabled = enabled, onClick = {
            onValueChange(if (value == null) globalValue.orEmpty() else null)
        }) { Text("$label：${if (value == null) "继承全局（点击设为覆盖）" else "使用覆盖值（点击继承）"}") }
        if (value != null) {
            OutlinedTextField(
                value = value.joinToString("\n"),
                onValueChange = { next -> onValueChange(if (next.isBlank()) emptyList() else next.split("\n")) },
                label = { Text("每行一项；留空表示明确清空") },
                minLines = 2,
                enabled = enabled,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

@Composable
private fun TriStateProfileSwitch(label: String, value: Boolean?, enabled: Boolean, onChange: (Boolean?) -> Unit) {
    var expanded by remember(label, value) { mutableStateOf(false) }
    Row {
        TextButton(enabled = enabled, onClick = { expanded = true }) {
            Text("$label：${when (value) { null -> "未设置（关闭）"; true -> "开启"; false -> "关闭" }}")
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            listOf<Boolean?>(null, false, true).forEach { option ->
                DropdownMenuItem(
                    text = { Text(when (option) { null -> "未设置（关闭）"; true -> "开启"; false -> "关闭" }) },
                    onClick = { expanded = false; onChange(option) },
                )
            }
        }
    }
}

@Composable
private fun HorizontalDividerCompat() {
    androidx.compose.material3.HorizontalDivider(modifier = Modifier.padding(vertical = 2.dp))
}
