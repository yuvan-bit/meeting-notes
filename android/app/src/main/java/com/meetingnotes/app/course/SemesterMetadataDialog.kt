package com.meetingnotes.app.course

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Holds exactly the view shown when editing began; never refreshes a generation at commit. */
@Composable
internal fun SemesterMetadataDialog(
    view: SemesterLocalView,
    store: SemesterLocalStore,
    onClose: () -> Unit,
    onSaved: (SemesterLocalView) -> Unit,
    onUnavailable: (String) -> Unit,
) {
    val original = view.snapshot ?: return
    val scope = rememberCoroutineScope()
    var title by remember { mutableStateOf(original.title) }
    var timezone by remember { mutableStateOf(original.timezone) }
    var error by remember { mutableStateOf("") }
    var confirmation by remember { mutableStateOf<Pair<String, String>?>(null) }
    var busy by remember { mutableStateOf(false) }
    var stopped by remember { mutableStateOf(false) }

    fun save(confirmed: Pair<String, String>) {
        if (busy || stopped) return
        busy = true
        scope.launch {
            try {
                val saved = withContext(Dispatchers.IO) {
                    store.updateMetadataConfirmed(view, confirmed.first, confirmed.second)
                }
                onSaved(saved)
                onClose()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                error = when (failure) {
                    is SemesterGenerationMismatchException, is SemesterOwnerMismatchException,
                    is SemesterLocalSessionChangedException -> "课表或连接状态已变化，请退出课表后重新进入核对。"
                    else -> "无法确认学期设置是否已保存，请退出课表后重新进入核对。"
                }
                stopped = true
                onUnavailable(error)
            } finally { busy = false }
        }
    }

    AlertDialog(
        onDismissRequest = { if (!busy) onClose() },
        properties = DialogProperties(dismissOnBackPress = !busy, dismissOnClickOutside = !busy),
        title = { Text("学期名称与时区") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                OutlinedTextField(
                    value = title,
                    onValueChange = { if (it.length <= 800) { title = it; error = "" } },
                    label = { Text("学期名称") },
                    supportingText = { Text("最多 200 个字符") },
                    enabled = !busy && !stopped,
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = timezone,
                    onValueChange = { if (it.length <= 100) { timezone = it; error = "" } },
                    label = { Text("学校 IANA 时区") },
                    placeholder = { Text("Asia/Shanghai") },
                    supportingText = { Text("例如 Asia/Shanghai、America/New_York") },
                    enabled = !busy && !stopped,
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Text("课程日期和钟点会按此学校时区解释，今天和时间线也会随之显示。保存前请核对学校所在时区。", style = MaterialTheme.typography.bodySmall)
                if (error.isNotEmpty()) Text(error, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
            }
        },
        confirmButton = {
            TextButton(enabled = !busy && !stopped, onClick = {
                try { confirmation = validateSemesterMetadata(title, timezone) }
                catch (failure: IllegalArgumentException) { error = failure.message ?: "请核对学期名称和 IANA 时区。" }
            }) { Text("核对并保存…") }
        },
        dismissButton = { TextButton(enabled = !busy, onClick = onClose) { Text(if (stopped) "关闭" else "取消") } },
    )

    confirmation?.let { next ->
        AlertDialog(
            onDismissRequest = { confirmation = null },
            title = { Text("保存这些学期设置？") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("名称：${next.first}")
                    Text("学校时区：${original.timezone} → ${next.second}")
                    Text("首周周一 ${original.semester.monday} · ${original.semester.weeks} 周 · ${original.semester.rows.size} 次课")
                    Text("课程的原有日期、钟点及身份会保留。时区改变会影响后续发布时换算出的实际时间，不会修正历史录音。此次只保存本机设置，已有待发布请求仍使用当时确认的内容。")
                }
            },
            confirmButton = { TextButton(onClick = { confirmation = null; save(next) }) { Text("确认保存本机设置") } },
            dismissButton = { TextButton(onClick = { confirmation = null }) { Text("返回修改") } },
        )
    }
}
