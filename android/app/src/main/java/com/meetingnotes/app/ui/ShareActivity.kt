package com.meetingnotes.app.ui

import android.content.Intent
import android.os.Bundle
import android.net.Uri
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import com.meetingnotes.app.MeetingApp
import com.meetingnotes.app.capture.LocalCheckWorker
import com.meetingnotes.app.capture.recognizeChatImage
import com.meetingnotes.app.capture.ocrMessages
import com.meetingnotes.app.data.chat.CapturedMessage
import com.meetingnotes.app.data.chat.ChatText
import com.meetingnotes.app.ui.theme.MeetingTheme
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.UUID

// Keep edits across rotation without putting a potentially large private message in the saved-state Bundle.
class ShareDraft : ViewModel() {
    var text by mutableStateOf<String?>(null)
    var title by mutableStateOf("手动转发")
    var images by mutableStateOf<List<Uri>>(emptyList())
    var imagesRead by mutableStateOf(false)
    var ocrRows by mutableStateOf<List<String>>(emptyList())
    var ocrConfidence by mutableStateOf<Double?>(null)
    var originalTime by mutableStateOf("")
}

class ShareActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val draft = ViewModelProvider(this)[ShareDraft::class.java]
        // Selected text stays read-only in the source app. Saving still requires explicit review.
        val key = if (intent.action == Intent.ACTION_PROCESS_TEXT) Intent.EXTRA_PROCESS_TEXT else Intent.EXTRA_TEXT
        if (draft.text == null) draft.text = intent.getCharSequenceExtra(key)?.toString().orEmpty()
        if (!draft.imagesRead && draft.images.isEmpty() && intent.type?.startsWith("image/") == true) {
            @Suppress("DEPRECATION")
            val streams = if (intent.action == Intent.ACTION_SEND_MULTIPLE)
                intent.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM).orEmpty()
            else listOfNotNull(intent.getParcelableExtra<Uri>(Intent.EXTRA_STREAM))
            draft.images = (streams + (0 until (intent.clipData?.itemCount ?: 0)).mapNotNull {
                intent.clipData?.getItemAt(it)?.uri
            }).filter { it.scheme == "content" }.distinct().take(5)
        }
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
    var recognizing by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val cleanTitle = remember(title) { ChatText.normalize(title) }
    val content = remember(text) { ChatText.normalize(text) }
    if (!container.settings.isPaired) {
        Text("请先联网登录账号，再导入聊天内容。", modifier = Modifier.padding(24.dp))
        return
    }
    val timestamp = remember(draft.originalTime) {
        if (draft.originalTime.isBlank()) null else runCatching {
            val local = LocalDateTime.parse(draft.originalTime.trim(), DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm"))
            val zone = ZoneId.systemDefault()
            require(zone.rules.getValidOffsets(local).size == 1)
            local.atZone(zone).toInstant().also { require(!it.isAfter(Instant.now().plusSeconds(60))) }
        }.getOrNull()
    }
    val valid = !recognizing && content.length in 1..20_000 && cleanTitle.length in 1..200 &&
        (draft.originalTime.isBlank() || timestamp != null)
    val selectImage = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) { draft.images = uris.take(5); draft.imagesRead = false }
    }
    LaunchedEffect(draft.images, draft.imagesRead) {
        if (draft.images.isEmpty() || draft.imagesRead) return@LaunchedEffect
        recognizing = true
        error = null
        try {
            val results = withContext(Dispatchers.Default) { draft.images.map { recognizeChatImage(context, it) } }
            draft.ocrRows = results.flatMap { it.rows }
            draft.ocrConfidence = results.minOf { it.confidence }
            draft.text = listOf(text.takeIf { it.isNotBlank() }, draft.ocrRows.joinToString("\n")).filterNotNull().joinToString("\n")
            draft.imagesRead = true
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (failure: Exception) { error = failure.message ?: "图片识别失败，请重选或手动输入。"; draft.imagesRead = true }
        finally { recognizing = false }
    }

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
                        postedAt = timestamp?.toString() ?: now,
                        postedAtSource = if (timestamp != null) "manual" else "approx",
                        capturedAt = now,
                        captureMethod = "manual",
                        fidelity = "high",
                        contentHash = ChatText.hash(content),
                        stableSourceId = source?.id?.takeIf { it.startsWith("sr_") },
                        ocrRows = draft.ocrRows, ocrConfidence = draft.ocrConfidence,
                        userConfirmedTime = timestamp != null,
                    )
                    val messages = if (draft.ocrRows.isEmpty()) listOf(message) else
                        ocrMessages(message, draft.ocrRows, draft.ocrConfidence ?: 0.0)
                    container.captureBuffer.accept(messages, checkLocally = container.settings.deviceKind != "capture")
                    LocalCheckWorker.checkNow(application)
                    val messageIds = messages.map { it.clientMsgId }.toSet()
                    val processed = messageIds.none { it in container.captureBuffer.state.value.localPending }
                    when {
                        !processed -> "已保存，手机将重试识别。请核对待办"
                        container.todoStore.items().any { task -> task.sourceClientMsgIds.any { it in messageIds } } -> "已加入待办，请核对时间"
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

    Box(
        modifier = Modifier.fillMaxSize().safeDrawingPadding(),
        contentAlignment = Alignment.TopCenter,
    ) {
      Column(
        modifier = Modifier
            .widthIn(max = 640.dp)
            .fillMaxWidth()
            .fillMaxHeight()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
      ) {
        Text("补录聊天与图片", style = MaterialTheme.typography.headlineSmall)
        Text(
            "选择原平台、会话与消息时间。图片在本机识别，确认后的文字联网后同步到你的账号；不上传原图。",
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
        OutlinedButton(enabled = !saving && !recognizing, onClick = { selectImage.launch(arrayOf("image/*")) }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
            Text(if (recognizing) "正在本机识别图片…" else "从本机选择聊天图片（最多 5 张）")
        }
        if (recognizing) LinearProgressIndicator(Modifier.fillMaxWidth())
        if (draft.ocrRows.isNotEmpty()) Text(
            "已读取 ${draft.ocrRows.size} 行文字。请核对姓名、数字、行列与时间，复杂排版可能漏读。",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        OutlinedTextField(
            enabled = !saving, value = draft.originalTime, onValueChange = { draft.originalTime = it },
            label = { Text("原消息时间（可留空）") },
            placeholder = { Text("2026-12-18 09:30") },
            supportingText = {
                Text(when {
                    draft.originalTime.isBlank() -> "按 ${ZoneId.systemDefault().id} 解释；留空时截止日期与历史身份需要核对。"
                    timestamp == null -> "请按 年-月-日 时:分 填写有效的本地时间。"
                    else -> "已按 ${ZoneId.systemDefault().id} 识别为有效时间。"
                })
            },
            isError = draft.originalTime.isNotBlank() && timestamp == null,
            singleLine = true, modifier = Modifier.fillMaxWidth(),
        )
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
            onValueChange = { draft.text = it; draft.ocrRows = emptyList(); draft.ocrConfidence = null },
            isError = content.length > 20_000,
            label = { Text("消息内容") },
            minLines = 5,
            maxLines = 12,
            modifier = Modifier.fillMaxWidth(),
        )
        if (cleanTitle.length > 200 || content.length > 20_000) {
            Surface(color = MaterialTheme.colorScheme.errorContainer, shape = MaterialTheme.shapes.medium) {
                Text("会话名称最多 200 字，消息最多 2 万字。请缩短或分次补录。",
                    modifier = Modifier.fillMaxWidth().padding(12.dp), color = MaterialTheme.colorScheme.onErrorContainer)
            }
        }
        error?.let {
            Surface(color = MaterialTheme.colorScheme.errorContainer, shape = MaterialTheme.shapes.medium) {
                Text(it, modifier = Modifier.fillMaxWidth().padding(12.dp), color = MaterialTheme.colorScheme.onErrorContainer)
            }
        }
        Button(
            onClick = { save() },
            enabled = !saving && valid,
            modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp),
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
}
