package com.meetingnotes.app.ui

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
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
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.meetingnotes.app.MeetingApp
import com.meetingnotes.app.capture.CaptureUploadScheduler
import com.meetingnotes.app.data.chat.CapturedMessage
import com.meetingnotes.app.data.chat.ChatText
import com.meetingnotes.app.ui.theme.MeetingTheme
import kotlinx.coroutines.launch
import java.time.Instant
import java.util.UUID

class ShareActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val shared = intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString().orEmpty()
        setContent {
            MeetingTheme {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.background,
                ) {
                    ShareScreen(sharedText = shared, onDone = { finish() })
                }
            }
        }
    }
}

@Composable
private fun ShareScreen(sharedText: String, onDone: () -> Unit) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val container = (context.applicationContext as MeetingApp).container
    val scope = rememberCoroutineScope()
    var app by remember { mutableStateOf("wechat") }
    var title by remember { mutableStateOf("手动转发") }
    var text by remember { mutableStateOf(sharedText) }
    var saving by remember { mutableStateOf(false) }

    fun save() {
        if (saving || text.isBlank() || title.isBlank()) return
        saving = true
        val now = Instant.now().toString()
        val source = container.chatSources.addLocal(app, title)
        container.captureBuffer.add(
            listOf(
                CapturedMessage(
                    clientMsgId = UUID.randomUUID().toString(),
                    app = source.app,
                    title = source.title,
                    aliases = source.aliases,
                    text = ChatText.normalize(text).take(4000),
                    postedAt = now,
                    postedAtSource = "approx",
                    capturedAt = now,
                    captureMethod = "manual",
                    fidelity = "high",
                    contentHash = ChatText.hash(text),
                )
            )
        )
        CaptureUploadScheduler.enqueue(context)
        scope.launch {
            runCatching {
                container.chatSources.addRemote(container.api, app, title, provider = "manual")
            }
        }
        onDone()
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text("手动补录聊天", style = MaterialTheme.typography.headlineSmall)
        Text(
            "把选中的文字作为一条消息加入待办队列；不会读取其他聊天内容。",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(
                selected = app == "wechat",
                onClick = { app = "wechat" },
                label = { Text("微信") },
            )
            FilterChip(
                selected = app == "wecom",
                onClick = { app = "wecom" },
                label = { Text("企业微信") },
            )
        }
        OutlinedTextField(
            value = title,
            onValueChange = { title = it.take(200) },
            label = { Text("会话标题") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        OutlinedTextField(
            value = text,
            onValueChange = { text = it.take(4000) },
            label = { Text("消息内容") },
            minLines = 5,
            maxLines = 12,
            modifier = Modifier.fillMaxWidth(),
        )
        Button(
            onClick = { save() },
            enabled = !saving && text.isNotBlank() && title.isNotBlank(),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text("加入待办队列")
        }
        Text(
            "原文会在 24 小时内清除；待办和 200 字证据保留。",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}
