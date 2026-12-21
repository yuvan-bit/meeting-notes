package com.meetingnotes.app.ui

import android.widget.TextView
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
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
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.meetingnotes.app.MeetingApp
import com.meetingnotes.app.data.NoteDetail
import com.meetingnotes.app.data.NoteEnhancementException
import com.meetingnotes.app.data.NoteEnhancementFiles
import com.meetingnotes.app.data.NoteEnhancementTransport
import com.meetingnotes.app.data.NoteLearningDraft
import com.meetingnotes.app.ui.theme.AdaptiveShape
import io.noties.markwon.AbstractMarkwonPlugin
import io.noties.markwon.Markwon
import io.noties.markwon.core.MarkwonTheme
import io.noties.markwon.ext.tables.TablePlugin
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.UUID

data class NoteAiAskTarget(
    val highlightId: String,
    val quote: String,
    val revision: String,
)

private data class AskExchange(
    val question: String,
    val answer: String,
    val state: String,
    val citations: List<String>,
)

/**
 * Screen-level AI question overlay: stays alive outside the lazy note list, keeps the
 * question visible while streaming, and renders Markdown with copyable code blocks.
 */
@Composable
fun NoteAiAskOverlay(
    note: NoteDetail,
    target: NoteAiAskTarget,
    renderedRevision: String,
    onDismiss: () -> Unit,
    onDraftUpdated: () -> Unit,
    onAnswerSettled: () -> Unit,
) {
    val context = LocalContext.current
    val settings = remember { (context.applicationContext as MeetingApp).container.settings }
    val owner = remember(settings) { runCatching { settings.localDataOwnerScope }.getOrNull().orEmpty() }
    val directory = remember(owner, note.jobId) {
        runCatching {
            owner.takeIf { it.isNotBlank() }?.let { NoteEnhancementFiles.directory(context, it, note.jobId) }
        }.getOrNull()
    }
    val transport = remember(owner, note.jobId, settings.isPaired, settings.deviceId, settings.token) {
        runCatching { NoteEnhancementTransport(settings) }.getOrNull()
    }
    val initial = remember(owner, note.jobId, target.highlightId, target.revision) {
        runCatching {
            val loaded = directory?.let { NoteEnhancementFiles.loadDraft(it) } ?: NoteLearningDraft()
            if (loaded.highlightId == target.highlightId && loaded.revision == target.revision) {
                loaded to false
            } else {
                loaded.copy(
                    highlightId = target.highlightId,
                    revision = target.revision,
                    question = "",
                    requestId = UUID.randomUUID().toString(),
                    answer = null,
                ) to true
            }
        }
    }
    val stateKey = listOf(owner, note.jobId, target.highlightId, target.revision)
    var draft by remember(stateKey) {
        mutableStateOf(
            initial.getOrNull()?.first ?: NoteLearningDraft(
                highlightId = target.highlightId,
                revision = target.revision,
                requestId = UUID.randomUUID().toString(),
            )
        )
    }
    var question by remember(stateKey) {
        mutableStateOf(if (draft.answer == null) draft.question else "")
    }
    val initialDraft = initial.getOrNull()?.first
    var exchanges by remember(stateKey) {
        mutableStateOf(
            initialDraft?.takeIf {
                it.highlightId == target.highlightId && it.revision == target.revision &&
                    it.answer != null && it.question.isNotBlank()
            }?.let {
                listOf(AskExchange(
                    question = it.question,
                    answer = it.answer?.answer.orEmpty(),
                    state = it.answer?.state.orEmpty(),
                    citations = it.answer?.citations.orEmpty(),
                ))
            }.orEmpty()
        )
    }
    var historyGeneration by remember(stateKey) { mutableStateOf(0) }
    var submittedQuestion by remember(stateKey) { mutableStateOf("") }
    var streamingText by remember(stateKey) { mutableStateOf("") }
    var busy by remember(stateKey) { mutableStateOf(false) }
    var retryRequestId by remember(stateKey) { mutableStateOf("") }
    var retryQuestion by remember(stateKey) { mutableStateOf("") }
    var error by remember(stateKey) {
        mutableStateOf(initial.exceptionOrNull()?.let { "原提问草稿无法读取，已保留原文件；本次提问会重新保存草稿。" })
    }
    var quoteExpanded by remember(target.highlightId) { mutableStateOf(false) }
    val targetStale = target.revision != renderedRevision
    val scope = rememberCoroutineScope()
    val keyboard = LocalSoftwareKeyboardController.current
    val focusRequester = remember { FocusRequester() }
    val scrollState = rememberScrollState()
    var autoFollow by remember { mutableStateOf(true) }

    val needsInitialSave = initial.getOrNull()?.second == true

    fun close() {
        keyboard?.hide()
        onDismiss()
    }

    LaunchedEffect(needsInitialSave, targetStale) {
        if (!needsInitialSave || targetStale) return@LaunchedEffect
        val active = transport ?: return@LaunchedEffect
        val dir = directory ?: return@LaunchedEffect
        val saved = withContext(Dispatchers.IO) {
            runCatching { active.withCurrentSession { NoteEnhancementFiles.saveDraft(dir, draft) } }.isSuccess
        }
        if (saved) onDraftUpdated()
        else if (error == null) error = "草稿暂时无法保存，提问可能无法保留"
    }

    LaunchedEffect(Unit) {
        if (draft.answer == null) {
            delay(180)
            runCatching { focusRequester.requestFocus() }
            runCatching { keyboard?.show() }
        }
    }

    LaunchedEffect(owner, note.jobId, target.highlightId, target.revision, transport, historyGeneration) {
        val active = transport ?: return@LaunchedEffect
        try {
            val page = active.loadQuestionHistory(note.jobId, target.highlightId, limit = 20)
            if (page.items.any { it.highlightId != target.highlightId }) return@LaunchedEffect
            val loaded = page.items
                .filter { it.answer.isNotBlank() }
                .reversed()
                .map { AskExchange(it.question, it.answer, it.state, it.citations) }
            if (loaded.isNotEmpty()) exchanges = loaded
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // Offline or history unavailable: keep the local draft answer and current thread.
        }
    }

    LaunchedEffect(scrollState) {
        snapshotFlow { scrollState.isScrollInProgress to scrollState.value }.collect { (scrolling, value) ->
            if (scrolling) autoFollow = value >= scrollState.maxValue - 96
        }
    }

    val hasThread = exchanges.isNotEmpty() || busy || streamingText.isNotBlank() || submittedQuestion.isNotBlank()

    LaunchedEffect(exchanges.size, streamingText.length, submittedQuestion, error) {
        if (!autoFollow) return@LaunchedEffect
        repeat(2) {
            withFrameNanos { }
            if (autoFollow && !scrollState.isScrollInProgress) scrollState.scrollTo(scrollState.maxValue)
        }
    }

    fun submit() {
        if (busy) return
        val trimmed = question.trim()
        if (trimmed.isEmpty()) return
        if (targetStale) {
            error = "原选区已失效，请刷新笔记后重新定位知识点。"
            return
        }
        val active = transport
        val dir = directory
        if (active == null) {
            error = "连接不可用，请稍后重试；问题已保留在输入框。"
            return
        }
        if (dir == null) {
            error = "本机存储不可用，无法保存提问，请稍后重试。"
            return
        }
        val canReuse = retryRequestId.isNotBlank() && retryQuestion == trimmed
        val usedReusedId = canReuse
        val prepared = draft.copy(
            highlightId = target.highlightId,
            revision = target.revision,
            question = trimmed,
            // Draft request ids from earlier failed attempts may belong to an "uncertain"
            // server row that always answers 409. Only reuse an id for a transient retry
            // made in this open dialog; every other send gets a fresh idempotency key.
            requestId = if (canReuse) retryRequestId else UUID.randomUUID().toString(),
            answer = null,
        )
        retryRequestId = ""
        retryQuestion = ""
        busy = true
        error = null
        streamingText = ""
        submittedQuestion = trimmed
        question = ""
        scope.launch {
            var saved = false
            try {
                saved = withContext(Dispatchers.IO) {
                    runCatching { active.withCurrentSession { NoteEnhancementFiles.saveDraft(dir, prepared) } }.isSuccess
                }
                if (!saved) throw java.io.IOException("提问尚未可靠保存，请检查存储后重试。")
                draft = prepared
                onDraftUpdated()
                val result = active.askStreaming(note.jobId, prepared) { delta ->
                    withContext(Dispatchers.Main.immediate) { streamingText += delta }
                }
                val finalDraft = prepared.copy(answer = result)
                val finalSaved = withContext(Dispatchers.IO) {
                    runCatching { active.withCurrentSession { NoteEnhancementFiles.saveDraft(dir, finalDraft) } }.isSuccess
                }
                draft = finalDraft
                exchanges = exchanges + AskExchange(
                    question = prepared.question,
                    answer = result.answer,
                    state = result.state,
                    citations = result.citations,
                )
                streamingText = ""
                submittedQuestion = ""
                historyGeneration += 1
                onAnswerSettled()
                if (!finalSaved) error = "回答已生成，但本地草稿未能保存；可稍后刷新历史查看。"
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val ambiguous = e is NoteEnhancementException && e.status in setOf(0, 502)
                if (ambiguous) {
                    retryRequestId = prepared.requestId
                    retryQuestion = trimmed
                }
                error = if (e is NoteEnhancementException && e.status == 409 && usedReusedId) {
                    "上次请求的结果尚未确认，已准备好重新发送；请再点一次发送。"
                } else {
                    askErrorMessage(e)
                }
                if (saved) {
                    draft = prepared
                    onDraftUpdated()
                }
                if (streamingText.isBlank()) submittedQuestion = ""
                if (question.isBlank()) question = trimmed
            } finally {
                busy = false
            }
        }
    }

    BackHandler { close() }

    Box(Modifier.fillMaxSize()) {
        Box(
            Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = if (busy) 0.34f else 0.48f))
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    enabled = !busy,
                ) { close() }
        )
        Box(
            Modifier
                .fillMaxSize()
                .windowInsetsPadding(WindowInsets.safeDrawing)
                .padding(horizontal = 10.dp, vertical = 8.dp),
            contentAlignment = Alignment.BottomCenter,
        ) {
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 680.dp)
                    .heightIn(max = (LocalConfiguration.current.screenHeightDp * 0.86f).dp)
                    .pointerInput(Unit) { detectTapGestures(onTap = {}) },
                shape = AdaptiveShape(RoundedCornerShape(30.dp)),
                color = MaterialTheme.colorScheme.surface,
                tonalElevation = 3.dp,
                shadowElevation = 20.dp,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f)),
            ) {
                Column(Modifier.fillMaxWidth().padding(top = 8.dp)) {
                    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                        Box(
                            Modifier
                                .width(36.dp)
                                .height(4.dp)
                                .background(
                                    MaterialTheme.colorScheme.outlineVariant,
                                    RoundedCornerShape(2.dp),
                                )
                        )
                    }

                    Row(
                        Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, top = 6.dp, bottom = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(
                            Modifier
                                .size(34.dp)
                                .clip(CircleShape)
                                .background(MaterialTheme.colorScheme.primaryContainer),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                Icons.Filled.AutoAwesome,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onPrimaryContainer,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                        Spacer(Modifier.width(10.dp))
                        Column(Modifier.weight(1f)) {
                            Text("问 AI", style = MaterialTheme.typography.titleMedium)
                            Text(
                                "只围绕当前高亮内容回答",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        IconButton(onClick = { close() }) {
                            Icon(
                                Icons.Filled.Close,
                                contentDescription = "关闭",
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }

                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp)
                            .clickable(role = Role.Button) { quoteExpanded = !quoteExpanded },
                        shape = AdaptiveShape(RoundedCornerShape(16.dp)),
                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
                    ) {
                        Row(
                            Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 9.dp),
                            verticalAlignment = Alignment.Top,
                        ) {
                            Text(
                                "“",
                                style = MaterialTheme.typography.titleLarge,
                                color = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.padding(end = 4.dp),
                            )
                            Column(Modifier.weight(1f)) {
                                Text(
                                    "高亮原文",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.primary,
                                )
                                Text(
                                    target.quote,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    maxLines = if (quoteExpanded) 8 else 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            if (target.quote.length > 56) {
                                Icon(
                                    if (quoteExpanded) Icons.Filled.KeyboardArrowUp else Icons.Filled.KeyboardArrowDown,
                                    contentDescription = if (quoteExpanded) "收起原文" else "展开原文",
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(20.dp),
                                )
                            }
                        }
                    }

                    if (hasThread) {
                        Column(
                            Modifier
                                .fillMaxWidth()
                                .weight(1f, fill = false)
                                .verticalScroll(scrollState)
                                .padding(horizontal = 16.dp, vertical = 10.dp),
                            verticalArrangement = Arrangement.spacedBy(14.dp),
                        ) {
                            exchanges.forEach { exchange ->
                                QuestionBubble(exchange.question)
                                AnswerContent(
                                    text = exchange.answer,
                                    stateNote = if (exchange.state == "succeeded") "" else answerStateMessage(exchange.state),
                                    streaming = false,
                                    citations = exchange.citations,
                                )
                            }

                            if (submittedQuestion.isNotBlank()) {
                                QuestionBubble(submittedQuestion)
                            }

                            if (busy && streamingText.isBlank()) {
                                Row(
                                    modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 2.dp)
                                    Spacer(Modifier.width(8.dp))
                                    Text(
                                        "正在理解问题并确认范围…",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            } else if (streamingText.isNotBlank()) {
                                AnswerContent(
                                    text = streamingText,
                                    stateNote = "",
                                    streaming = busy,
                                    citations = emptyList(),
                                )
                            }
                        }
                    } else {
                        Row(
                            Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                "把不懂的地方问出来，答案会结合这段原文流式生成。",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }

                    error?.let { message ->
                        Surface(
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
                            shape = AdaptiveShape(RoundedCornerShape(14.dp)),
                            color = MaterialTheme.colorScheme.errorContainer,
                        ) {
                            Row(
                                Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.Top,
                            ) {
                                Icon(
                                    Icons.Filled.ErrorOutline,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onErrorContainer,
                                    modifier = Modifier.size(18.dp),
                                )
                                Spacer(Modifier.width(8.dp))
                                Text(
                                    message,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onErrorContainer,
                                    modifier = Modifier.weight(1f),
                                )
                            }
                        }
                    }

                    Column(
                        Modifier.fillMaxWidth().padding(start = 14.dp, end = 14.dp, top = 8.dp, bottom = 10.dp)
                    ) {
                        Surface(
                            modifier = Modifier.fillMaxWidth(),
                            shape = AdaptiveShape(RoundedCornerShape(26.dp)),
                            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.7f)),
                        ) {
                            Row(
                                Modifier.fillMaxWidth().padding(start = 16.dp, end = 6.dp, top = 4.dp, bottom = 4.dp),
                                verticalAlignment = Alignment.Bottom,
                            ) {
                                BasicTextField(
                                    value = question,
                                    onValueChange = {
                                        if (!busy && it.length <= 600) {
                                            question = it
                                            if (error != null) error = null
                                        }
                                    },
                                    modifier = Modifier
                                        .weight(1f)
                                        .padding(vertical = 11.dp)
                                        .focusRequester(focusRequester),
                                    enabled = !busy,
                                    textStyle = MaterialTheme.typography.bodyLarge.copy(
                                        color = MaterialTheme.colorScheme.onSurface,
                                    ),
                                    cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                                    maxLines = 4,
                                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                                    keyboardActions = KeyboardActions(onSend = { submit() }),
                                    decorationBox = { inner ->
                                        Box {
                                            if (question.isEmpty()) {
                                                Text(
                                                    if (exchanges.isNotEmpty() || busy) "继续追问…" else "输入你的问题…",
                                                    style = MaterialTheme.typography.bodyLarge,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.72f),
                                                )
                                            }
                                            inner()
                                        }
                                    },
                                )
                                Spacer(Modifier.width(6.dp))
                                FilledIconButton(
                                    onClick = { submit() },
                                    enabled = !busy && question.isNotBlank() && !targetStale,
                                    modifier = Modifier.size(42.dp),
                                    shape = CircleShape,
                                    colors = IconButtonDefaults.filledIconButtonColors(
                                        containerColor = MaterialTheme.colorScheme.primary,
                                        contentColor = MaterialTheme.colorScheme.onPrimary,
                                        disabledContainerColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f),
                                        disabledContentColor = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f),
                                    ),
                                ) {
                                    if (busy) {
                                        CircularProgressIndicator(
                                            modifier = Modifier.size(18.dp),
                                            strokeWidth = 2.dp,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    } else {
                                        Icon(
                                            Icons.AutoMirrored.Filled.Send,
                                            contentDescription = "发送",
                                            modifier = Modifier.size(19.dp),
                                        )
                                    }
                                }
                            }
                        }
                        Row(
                            Modifier.fillMaxWidth().padding(start = 4.dp, end = 4.dp, top = 6.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(
                                when {
                                    targetStale -> "原选区已失效，请刷新笔记后重新定位"
                                    busy -> "回答生成中，可继续等待完成"
                                    else -> "AI 会先判断问题是否围绕这段高亮"
                                },
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Text(
                                "${question.length}/600",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun QuestionBubble(question: String) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
        Surface(
            shape = AdaptiveShape(
                RoundedCornerShape(
                    topStart = 20.dp,
                    topEnd = 20.dp,
                    bottomStart = 20.dp,
                    bottomEnd = 6.dp,
                )
            ),
            color = MaterialTheme.colorScheme.primary,
        ) {
            Text(
                question,
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onPrimary,
            )
        }
    }
}

@Composable
private fun AnswerContent(
    text: String,
    stateNote: String,
    streaming: Boolean,
    citations: List<String>,
) {
    val textColor = MaterialTheme.colorScheme.onSurface.toArgb()
    val linkColor = MaterialTheme.colorScheme.primary.toArgb()
    val codeBackground = MaterialTheme.colorScheme.surfaceVariant.toArgb()
    val blocks = remember(text) { NoteAnswerMarkdown.parse(text) }

    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                Modifier
                    .size(22.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.primaryContainer),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    Icons.Filled.AutoAwesome,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onPrimaryContainer,
                    modifier = Modifier.size(13.dp),
                )
            }
            Spacer(Modifier.width(7.dp))
            Text("AI 回答", style = MaterialTheme.typography.labelLarge)
            if (streaming) {
                Spacer(Modifier.width(8.dp))
                CircularProgressIndicator(Modifier.size(12.dp), strokeWidth = 1.5.dp)
                Spacer(Modifier.width(5.dp))
                Text(
                    if (text.isBlank()) "思考中…" else "回答中…",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Spacer(Modifier.weight(1f))
            if (text.isNotBlank()) CopyChip(text = text, label = "复制")
        }

        if (blocks.isEmpty() && stateNote.isNotBlank()) {
            StateNotice(stateNote)
        } else {
            blocks.forEachIndexed { index, block ->
                when (block) {
                    is NoteAnswerBlock.Prose -> MarkdownProse(
                        markdown = block.markdown,
                        textColor = textColor,
                        linkColor = linkColor,
                        codeBackground = codeBackground,
                    )
                    is NoteAnswerBlock.Code -> CodeBlockCard(
                        language = block.language,
                        code = block.code,
                        streaming = streaming && index == blocks.lastIndex,
                    )
                }
            }
            if (stateNote.isNotBlank()) StateNotice(stateNote)
        }

        if (!streaming && citations.isNotEmpty()) {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = AdaptiveShape(RoundedCornerShape(14.dp)),
                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
            ) {
                Column(
                    Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 9.dp),
                    verticalArrangement = Arrangement.spacedBy(3.dp),
                ) {
                    Text(
                        "引用原文",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary,
                    )
                    citations.forEach { citation ->
                        Text(
                            "· $citation",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun StateNotice(message: String) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = AdaptiveShape(RoundedCornerShape(14.dp)),
        color = MaterialTheme.colorScheme.tertiaryContainer.copy(alpha = 0.7f),
    ) {
        Text(
            message,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onTertiaryContainer,
        )
    }
}

@Composable
private fun MarkdownProse(
    markdown: String,
    textColor: Int,
    linkColor: Int,
    codeBackground: Int,
) {
    val context = LocalContext.current
    val normalized = remember(markdown) { NoteAnswerMarkdown.normalizeEmphasis(markdown) }
    val markwon = remember(context, linkColor, codeBackground, textColor) {
        Markwon.builder(context)
            .usePlugin(TablePlugin.create(context))
            .usePlugin(object : AbstractMarkwonPlugin() {
                override fun configureTheme(builder: MarkwonTheme.Builder) {
                    builder
                        .linkColor(linkColor)
                        .codeBackgroundColor(codeBackground)
                        .codeTextColor(textColor)
                        .codeBlockBackgroundColor(codeBackground)
                        .codeBlockTextColor(textColor)
                        .blockQuoteColor(linkColor)
                        .headingBreakHeight(0)
                }
            })
            .build()
    }
    AndroidView(
        modifier = Modifier.fillMaxWidth(),
        factory = { ctx ->
            TextView(ctx).apply {
                setTextIsSelectable(true)
                textSize = 15f
                setLineSpacing(4f, 1f)
            }
        },
        update = { view ->
            val renderKey = "${System.identityHashCode(markwon)}:$textColor:$linkColor:$normalized"
            view.setTextColor(textColor)
            view.setLinkTextColor(linkColor)
            if (view.tag != renderKey) {
                view.tag = renderKey
                markwon.setMarkdown(view, normalized)
            }
        },
    )
}

@Composable
private fun CodeBlockCard(
    language: String,
    code: String,
    streaming: Boolean,
) {
    val shape = AdaptiveShape(RoundedCornerShape(14.dp))
    Column(
        Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.82f))
            .border(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.7f), shape)
    ) {
        Row(
            Modifier
                .fillMaxWidth()
                .background(MaterialTheme.colorScheme.surfaceVariant)
                .padding(start = 14.dp, end = 6.dp, top = 3.dp, bottom = 3.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                language.ifBlank { "代码" },
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                fontFamily = FontFamily.Monospace,
            )
            Spacer(Modifier.weight(1f))
            CopyChip(text = code, label = "复制", enabled = code.isNotBlank())
        }
        Box(
            Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 14.dp, vertical = 12.dp),
        ) {
            if (code.isEmpty() && streaming) {
                Text(
                    "正在生成代码…",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                Text(
                    code,
                    style = MaterialTheme.typography.bodySmall.copy(
                        fontFamily = FontFamily.Monospace,
                        fontSize = 13.sp,
                        lineHeight = 20.sp,
                    ),
                    color = MaterialTheme.colorScheme.onSurface,
                    softWrap = false,
                )
            }
        }
    }
}

@Composable
private fun CopyChip(
    text: String,
    label: String = "复制",
    enabled: Boolean = true,
    modifier: Modifier = Modifier,
) {
    val clipboard = LocalClipboardManager.current
    var copied by remember(text) { mutableStateOf(false) }
    LaunchedEffect(copied) {
        if (copied) {
            delay(1500)
            copied = false
        }
    }
    TextButton(
        onClick = {
            clipboard.setText(AnnotatedString(text))
            copied = true
        },
        enabled = enabled,
        modifier = modifier,
        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
    ) {
        Icon(
            if (copied) Icons.Filled.Check else Icons.Filled.ContentCopy,
            contentDescription = null,
            modifier = Modifier.size(15.dp),
        )
        Spacer(Modifier.width(4.dp))
        Text(
            if (copied) "已复制" else label,
            style = MaterialTheme.typography.labelSmall,
        )
    }
}

private fun answerStateMessage(state: String): String = when (state) {
    "out_of_scope" -> "这个问题超出当前知识点范围，换个围绕这段原文的问法试试。"
    "uncertain" -> "上次回答结果尚未确认，可稍后刷新历史查看。"
    "stale" -> "原文已更新，这条旧回答已过期。"
    "failed" -> "上次回答未完成，请重新提问。"
    "submitting", "reconciling" -> "上次回答仍在处理中，请稍后刷新历史确认。"
    "succeeded" -> ""
    else -> "回答状态：$state"
}

private fun askErrorMessage(error: Throwable): String = when (error) {
    is NoteEnhancementException -> when (error.status) {
        401 -> "连接已失效，请返回重新登录；问题已保留。"
        403, 404 -> "当前知识点不可用，可能已被移除；请刷新笔记后重试。"
        409 -> "内容刚刚更新，或上一次提问还没确认；请稍后刷新历史再试。"
        413 -> "内容过长，请精简问题后重试。"
        422 -> "这个问题需要围绕当前高亮内容来问，换个更相关的问法试试。"
        429 -> "提问有点频繁，稍等片刻再试。"
        503 -> "AI 暂时不可用，问题已保留，稍后再试。"
        502 -> "网络不稳定或回答中断，请稍后重试。"
        else -> error.message ?: "回答未完成，请稍后重试。"
    }
    else -> error.message?.takeIf { it.isNotBlank() } ?: "回答未完成，请稍后重试。"
}
