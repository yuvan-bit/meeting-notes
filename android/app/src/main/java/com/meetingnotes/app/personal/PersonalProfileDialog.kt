package com.meetingnotes.app.personal

import com.meetingnotes.app.data.ApiClient
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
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
import java.time.Instant
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Local-only first global editor; the AppContainer must supply its process-singleton Store. */
@Composable
internal fun PersonalProfileDialog(
    store: PersonalProfileStore,
    api: ApiClient,
    syncController: () -> PersonalProfileSyncController,
    onClose: () -> Unit,
    onSaved: (PersonalProfileView) -> Unit = {},
    onUnavailable: (String) -> Unit = {},
) {
    val scope = rememberCoroutineScope()
    var view by remember(store) { mutableStateOf<PersonalProfileView?>(null) }
    var inspectedAt by remember(store) { mutableStateOf<Instant?>(null) }
    var selection by remember(store) { mutableStateOf<PersonalProfileSelection?>(null) }
    var names by remember(store) { mutableStateOf("") }
    var classes by remember(store) { mutableStateOf("") }
    var groups by remember(store) { mutableStateOf("") }
    var roles by remember(store) { mutableStateOf("") }
    var courseIds by remember(store) { mutableStateOf(emptyList<String>()) }
    var error by remember(store) { mutableStateOf("") }
    var busy by remember(store) { mutableStateOf(true) }
    var stopped by remember(store) { mutableStateOf(false) }
    var preview by remember(store) { mutableStateOf<PersonalProfileChangePreview?>(null) }
    var clearing by remember(store) { mutableStateOf(false) }
    var showSourceEditor by remember(store) { mutableStateOf(false) }
    var showSyncDialog by remember(store) { mutableStateOf(false) }

    fun unavailable(failure: Exception) {
        error = when (failure) {
            is PersonalProfileGenerationMismatchException, is PersonalProfileOwnerMismatchException,
            is PersonalProfileSessionChangedException -> "档案或连接状态已变化，请关闭后重新进入核对。"
            is PersonalProfileStorageUnavailableException -> "保存结果无法确认，本次档案会话已停用；请重启应用后核对。"
            else -> "无法读取或确认档案状态，请关闭后核对。"
        }
        stopped = true
        onUnavailable(error)
    }

    LaunchedEffect(store) {
        try {
            val loaded = withContext(Dispatchers.IO) { store.load() }
            val at = Instant.now()
            val selected = resolvePersonalProfile(loaded.history, null, at)
            view = loaded
            inspectedAt = at
            selection = selected
            val fields = (selected as? PersonalProfileSelection.Resolved)?.fields ?: PersonalProfileFields()
            names = fields.names.joinToString("\n")
            classes = fields.classNames.joinToString("\n")
            groups = fields.groups.joinToString("\n")
            roles = fields.roles.joinToString("\n")
            courseIds = fields.courseIds
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (failure: Exception) { unavailable(failure) }
        finally { busy = false }
    }

    fun commit(candidate: PersonalProfileHistory?) {
        val captured = view ?: return
        if (busy || stopped) return
        busy = true
        scope.launch {
            try {
                val saved = withContext(Dispatchers.IO) {
                    if (candidate == null) store.clearConfirmed(captured, confirmed = true)
                    else store.replaceConfirmed(captured, candidate, confirmed = true)
                }
                onSaved(saved)
                onClose()
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: Exception) { unavailable(failure) }
            finally { busy = false }
        }
    }

    val editable = !busy && !stopped && view != null &&
        (view?.history == null || selection is PersonalProfileSelection.Resolved)
    AlertDialog(
        onDismissRequest = { if (!busy) onClose() },
        properties = DialogProperties(dismissOnBackPress = !busy, dismissOnClickOutside = !busy),
        title = { Text("任务识别身份") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                Text("档案默认保存在本机。手动同步前会先读取服务器并显示完整历史，确认后才会写入同步队列；聊天正文和旧聊天身份设置不会随档案上传。",
                    style = MaterialTheme.typography.bodySmall)
                inspectedAt?.let { Text("本次核对时间（UTC）：" + it, style = MaterialTheme.typography.bodySmall) }
                when {
                    view == null -> Unit
                    view?.history == null -> Text("尚无全局档案，确认保存后建立第一份有效版本。")
                    selection is PersonalProfileSelection.Resolved -> {
                        val history = view?.history
                        Text("全局历史 " + (history?.versions?.size ?: 0) + " 版 · 来源覆盖 " +
                            (history?.sourceVersions?.size ?: 0) + " 版")
                        Text("保存会显示新的 UTC 生效起点，并明确关闭当前唯一版本；确认前请核对完整历史。",
                            style = MaterialTheme.typography.bodySmall)
                    }
                    selection is PersonalProfileSelection.AmbiguousGlobal -> Text(
                        "此时有多份全局档案同时生效，请核对下方历史；此入口暂不自动修复。", color = MaterialTheme.colorScheme.error)
                    else -> Text("此时没有有效全局档案，请核对下方历史；此入口暂不自动补写历史。",
                        color = MaterialTheme.colorScheme.error)
                }
                ProfileListField("姓名或昵称（最多 20 项）", names, editable) { names = it; error = "" }
                ProfileListField("班级（最多 30 项）", classes, editable) { classes = it; error = "" }
                ProfileListField("组别（最多 50 项）", groups, editable) { groups = it; error = "" }
                ProfileListField("角色（最多 30 项）", roles, editable) { roles = it; error = "" }
                Text("每行一项；留空表示清空。班级、组别和角色分别保存。每项最多 100 个字符。",
                    style = MaterialTheme.typography.bodySmall)
                ProfileValues("个人同步课程引用（只读）", courseIds)
                Text("独立云课表课程尚未关联到档案，此处不接受手工填写课程 ID。", style = MaterialTheme.typography.bodySmall)
                view?.history?.let { history ->
                    HorizontalDivider()
                    Text("现有完整历史", style = MaterialTheme.typography.titleSmall)
                    ProfileHistory(history)
                    TextButton(
                        enabled = !busy && !stopped && selection is PersonalProfileSelection.Resolved,
                        onClick = { showSourceEditor = true },
                    ) { Text("明确关联并编辑服务器来源…") }
                    TextButton(enabled = !busy && !stopped, onClick = { clearing = true }) { Text("清空本机全部档案…") }
                }
                TextButton(enabled = !busy && !stopped, onClick = { showSyncDialog = true }) {
                    Text("手动同步任务识别身份…")
                }
                if (error.isNotEmpty()) Text(error, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
            }
        },
        confirmButton = {
            TextButton(enabled = editable, onClick = {
                try {
                    val fields = PersonalProfileFields(
                        names = profileLines(names), classNames = profileLines(classes), courseIds = courseIds,
                        groups = profileLines(groups), roles = profileLines(roles),
                    )
                    val candidate = previewPersonalProfileChange(view?.history, fields, Instant.now())
                    val displayedVersionId = (selection as? PersonalProfileSelection.Resolved)?.globalVersionId
                    if (candidate.closedVersion?.versionId != displayedVersionId) {
                        stopped = true
                        error = "当前生效版本已变化，请关闭后重新进入核对。"
                    } else preview = candidate
                } catch (failure: IllegalArgumentException) { error = failure.message ?: "请核对档案内容和有效期。" }
            }) { Text("完整预览…") }
        },
        dismissButton = { TextButton(enabled = !busy, onClick = onClose) { Text(if (stopped) "关闭" else "取消") } },
    )

    preview?.let { change ->
        AlertDialog(
            onDismissRequest = { if (!busy) preview = null },
            properties = DialogProperties(dismissOnBackPress = !busy, dismissOnClickOutside = !busy),
            title = { Text("确认这一份档案历史？") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("新版本从以下 UTC 时刻生效，请确认设备时间正确：")
                    Text(change.effectiveAt)
                    change.closedVersion?.let { closed ->
                        Text("原全局版本 " + closed.versionId + " 的结束时刻将明确改为：" + closed.effectiveUntil)
                    }
                    Text("以下是确认后保存的完整内容，包括保留的历史和来源覆盖。来源覆盖会继续按原规则继承全局字段。")
                    ProfileHistory(change.history)
                    Text("历史消息仍按消息发生时间选择版本。此操作仅保存本机档案，不会上传或生成待办。",
                        style = MaterialTheme.typography.bodySmall)
                }
            },
            confirmButton = { TextButton(enabled = !busy, onClick = { preview = null; commit(change.history) }) { Text("确认生效时间并保存") } },
            dismissButton = { TextButton(enabled = !busy, onClick = { preview = null }) { Text("返回修改") } },
        )
    }

    if (clearing) AlertDialog(
        onDismissRequest = { if (!busy) clearing = false },
        properties = DialogProperties(dismissOnBackPress = !busy, dismissOnClickOutside = !busy),
        title = { Text("清空本机全部档案？") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("以下全局历史和来源覆盖将从本机档案中移除：")
                view?.history?.let { ProfileHistory(it) }
                Text("此操作不删除任何远端对象，也不清空各聊天已有的旧身份设置。")
            }
        },
        confirmButton = { TextButton(enabled = !busy, onClick = { clearing = false; commit(null) }) { Text("确认清空本机档案") } },
        dismissButton = { TextButton(enabled = !busy, onClick = { clearing = false }) { Text("取消") } },
    )

    if (showSourceEditor) PersonalSourceProfileDialog(
        store = store,
        api = api,
        onClose = { showSourceEditor = false },
        onSaved = { saved -> view = saved },
    )
    if (showSyncDialog) PersonalProfileSyncDialog(
        controllerFactory = syncController,
        onClose = { showSyncDialog = false },
        onApplied = { saved -> view = saved },
    )
}

@Composable
private fun ProfileListField(label: String, value: String, enabled: Boolean, onValueChange: (String) -> Unit) {
    OutlinedTextField(
        value = value, onValueChange = onValueChange, label = { Text(label) }, enabled = enabled,
        minLines = 2, modifier = Modifier.fillMaxWidth(),
    )
}

private fun profileLines(value: String): List<String> =
    if (value.isBlank()) emptyList() else value.split("\n")

@Composable
internal fun ProfileValues(label: String, values: List<String>?) {
    Text(label + "：" + when { values == null -> "继承全局"; values.isEmpty() -> "（空）"; else -> "\n" + values.joinToString("\n") },
        style = MaterialTheme.typography.bodySmall)
}

@Composable
internal fun ProfileHistory(history: PersonalProfileHistory) {
    Text("档案 ID：" + history.profileId, style = MaterialTheme.typography.bodySmall)
    history.versions.forEach { version ->
        HorizontalDivider()
        Text("全局版本：" + version.versionId, style = MaterialTheme.typography.titleSmall)
        Text("有效期 UTC：[" + (version.effectiveFrom ?: "无开始限制") + "，" + (version.effectiveUntil ?: "无结束限制") + ")",
            style = MaterialTheme.typography.bodySmall)
        ProfileValues("姓名或昵称", version.fields.names)
        ProfileValues("班级", version.fields.classNames)
        ProfileValues("个人同步课程引用", version.fields.courseIds)
        ProfileValues("组别", version.fields.groups)
        ProfileValues("角色", version.fields.roles)
    }
    history.sourceVersions.forEach { version ->
        HorizontalDivider()
        Text("来源覆盖：" + version.sourceId + " / " + version.versionId, style = MaterialTheme.typography.titleSmall)
        Text("有效期 UTC：[" + (version.effectiveFrom ?: "无开始限制") + "，" + (version.effectiveUntil ?: "无结束限制") + ")",
            style = MaterialTheme.typography.bodySmall)
        ProfileValues("姓名或昵称", version.fields.names)
        ProfileValues("班级", version.fields.classNames)
        ProfileValues("个人同步课程引用", version.fields.courseIds)
        ProfileValues("组别", version.fields.groups)
        ProfileValues("角色", version.fields.roles)
        Text("私聊：" + profileSwitch(version.fields.direct) + " · 全员：" + profileSwitch(version.fields.everyone),
            style = MaterialTheme.typography.bodySmall)
    }
}

private fun profileSwitch(value: Boolean?): String = when (value) { true -> "开启"; false -> "关闭"; null -> "未设置（关闭）" }
