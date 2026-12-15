package com.meetingnotes.app.ui

import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import com.meetingnotes.app.MeetingApp
import com.meetingnotes.app.capture.LocalCheckWorker
import com.meetingnotes.app.data.chat.CapturedMessage
import com.meetingnotes.app.data.chat.ChatText
import com.meetingnotes.app.ui.theme.MeetingTheme
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.Instant
import java.util.UUID

// Keep edits across rotation without putting a potentially large private message in the saved-state Bundle.
class ShareDraft : ViewModel() {
    var text by mutableStateOf<String?>(null)
    var title by mutableStateOf("手动转发")
}

class ShareActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val draft = ViewModelProvider(this)[ShareDraft::class.java]
        // Selected text stays read-only in the source app. Saving still requires explicit review.
        val key = if (intent.action == Intent.ACTION_PROCESS_TEXT) Intent.EXTRA_PROCESS_TEXT else Intent.EXTRA_TEXT
        if (draft.text == null) draft.text = intent.getCharSequenceExtra(key)?.toString().orEmpty()
        setContent {
            MeetingTheme {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.background,
                ) {
                    ShareScreen(draft = draft, onDone = { finish() })
                }
            }
        }
    }
}

@Composable
private fun ShareScreen(draft: ShareDraft, onDone: () -> Unit) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val container = (context.applicationContext as MeetingApp).container
    val scope = rememberCoroutineScope()
    val clientMsgId = rememberSaveable { UUID.randomUUID().toString() }
    var app by rememberSaveable { mutableStateOf("wechat") }
    val title = draft.title
    val text = draft.text.orEmpty()
    var saving by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val cleanTitle = remember(title) { ChatText.normalize(title) }
    val content = remember(text) { ChatText.normalize(text) }
    if (!container.settings.isPaired) {
        Text("请先在应用中完成配对，再分享聊天内容。", modifier = Modifier.padding(24.dp))
        return
    }
    val valid = content.length in 1..20_000 && cleanTitle.length in 1..200

    fun save() {
        if (saving || !valid) return
        saving = true
        error = null
        val application = context.applicationContext
        val providerApp = app
        scope.launch {
            val result = try {
                withContext(Dispatchers.IO) {
                    // Manual batches register their own source on upload. Sharing once must
                    // never opt the user into monitoring future notifications from this chat.
                    val key = ChatText.key(cleanTitle)
                    val source = container.chatSources.snapshot().singleOrNull { item ->
                        item.enabled && item.app == providerApp && (ChatText.key(item.title) == key ||
                            item.aliases.any { ChatText.key(it) == key })
                    }
                    val now = Instant.now().toString()
                    val message = CapturedMessage(
                        clientMsgId = clientMsgId,
                        app = providerApp,
                        title = source?.title ?: cleanTitle,
                        text = content,
                        postedAt = now,
                        postedAtSource = "approx",
                        capturedAt = now,
                        captureMethod = "manual",
                        fidelity = "high",
                        contentHash = ChatText.hash(content),
                    )
                    container.captureBuffer.accept(listOf(message), checkLocally = container.settings.deviceKind != "capture")
                    LocalCheckWorker.checkNow(application)
                    val processed = clientMsgId !in container.captureBuffer.state.value.localPending
                    when {
                        !processed -> "已保存，手机将重试识别。请核对待办"
                        container.todoStore.items().any { clientMsgId in it.sourceClientMsgIds } -> "已加入待办，请核对时间"
                        else -> "已补录，等待同步"
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                saving = false
                error = "保存失败，请检查手机剩余空间后重试。"
                return@launch
            }
            Toast.makeText(application, result, Toast.LENGTH_LONG).show()
            onDone()
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .safeDrawingPadding()
            .verticalScroll(rememberScrollState())
            .padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text("手动补录聊天", style = MaterialTheme.typography.headlineSmall)
        Text(
            "只补录这条文字，联网后同步到已配对的服务器。填入已设置的会话名称，可按你在群里的身份识别。",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(
                enabled = !saving,
                selected = app == "wechat",
                onClick = { app = "wechat" },
                label = { Text("微信") },
            )
            FilterChip(
                enabled = !saving,
                selected = app == "wecom",
                onClick = { app = "wecom" },
                label = { Text("企业微信") },
            )
        }
        OutlinedTextField(
            enabled = !saving,
            value = title,
            onValueChange = { draft.title = it },
            isError = cleanTitle.length > 200,
            label = { Text("会话标题") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        OutlinedTextField(
            enabled = !saving,
            value = text,
            onValueChange = { draft.text = it },
            isError = content.length > 20_000,
            label = { Text("消息内容") },
            minLines = 5,
            maxLines = 12,
            modifier = Modifier.fillMaxWidth(),
        )
        if (cleanTitle.length > 200 || content.length > 20_000) {
            Text("会话名称最多 200 字，消息最多 2 万字。请缩短或分次补录。", color = MaterialTheme.colorScheme.error)
        }
        error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        Button(
            onClick = { save() },
            enabled = !saving && valid,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(if (saving) "正在保存…" else "补录并识别待办")
        }
        Text(
            "补录时间可能与原消息不同，请核对截止日期。原文缓存期限为 24 小时，待办和最多 200 字依据会保留。",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}
