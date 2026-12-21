package com.meetingnotes.app.ui

import com.meetingnotes.app.ui.theme.AdaptiveShape
import com.meetingnotes.app.ui.theme.LocalCutawayUi
import com.meetingnotes.app.ui.cutaway.CutawayCaption
import com.meetingnotes.app.ui.cutaway.CutawayRule
import com.meetingnotes.app.ui.cutaway.CutawaySpectrum

import android.content.Context
import android.content.Intent
import android.widget.TextView
import android.text.Spannable
import android.text.TextPaint
import android.text.style.BackgroundColorSpan
import android.text.style.CharacterStyle
import android.os.SystemClock
import android.view.ActionMode
import android.view.Menu
import android.view.MenuItem
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Download
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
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
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.FileProvider
import com.meetingnotes.app.MeetingApp
import com.meetingnotes.app.data.NoteDetail
import com.meetingnotes.app.data.NoteEnhancementFiles
import com.meetingnotes.app.data.NoteFile
import com.meetingnotes.app.data.NoteHighlight
import com.meetingnotes.app.data.findNoteQuotePositions
import com.meetingnotes.app.data.noteTextRevision
import com.meetingnotes.app.data.noteUtf16Offset
import com.meetingnotes.app.util.formatBytes
import com.meetingnotes.app.util.formatIsoDate
import com.meetingnotes.app.util.formatSeconds
import com.meetingnotes.app.util.typeLabel
import io.noties.markwon.Markwon
import io.noties.markwon.ext.tables.TablePlugin
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import android.os.Environment

@Composable
fun NoteDetailScreen(jobId: String, onBack: () -> Unit) {
    val context = LocalContext.current
    val container = (context.applicationContext as MeetingApp).container
    val scope = rememberCoroutineScope()
    val cutaway = LocalCutawayUi.current
    val snackbarHostState = remember { SnackbarHostState() }

    val cached = remember(jobId) { container.noteCache.loadDetail(jobId) }
    var detail by remember(jobId) { mutableStateOf(cached) }
    var loading by remember(jobId) { mutableStateOf(cached == null) }
    var error by remember(jobId) { mutableStateOf<String?>(null) }
    var stale by remember(jobId) { mutableStateOf(false) }
    var reloadKey by remember { mutableStateOf(0) }
    var downloading by remember { mutableStateOf<String?>(null) }
    var selectedKnowledgeQuote by remember(jobId) { mutableStateOf("") }
    var askHighlightId by remember(jobId) { mutableStateOf("") }
    var knowledgeHighlights by remember(jobId) { mutableStateOf<List<NoteHighlight>>(emptyList()) }
    var panelDraftSync by remember(jobId) { mutableStateOf(0) }
    var panelHistoryRefresh by remember(jobId) { mutableStateOf(0) }
    val knowledgeColor = MaterialTheme.colorScheme.tertiaryContainer.toArgb()
    val renderedRevision = remember(detail?.minutesMarkdown) {
        detail?.minutesMarkdown?.let(::noteTextRevision)
    }

    fun openAskHighlight(highlightId: String) {
        val currentNote = detail ?: return
        val highlight = knowledgeHighlights.firstOrNull { it.highlightId == highlightId && !it.deleted }
        val revision = noteTextRevision(currentNote.minutesMarkdown)
        if (highlight == null || highlight.stale || highlight.revision != revision) {
            scope.launch { snackbarHostState.showSnackbar("这个知识点对应的原文已更新，请刷新后重新定位") }
            return
        }
        askHighlightId = highlightId
    }

    LaunchedEffect(jobId, reloadKey) {
        if (detail == null) loading = true
        error = null
        stale = false
        try {
            val fresh = container.api.noteDetail(jobId)
            detail = fresh
            container.noteCache.saveDetail(fresh)
            stale = false
        } catch (e: Exception) {
            if (detail == null) {
                error = e.message ?: "加载笔记失败"
            } else {
                stale = true
            }
        } finally {
            loading = false
        }
    }

    LaunchedEffect(jobId, detail?.minutesMarkdown) {
        val currentNote = detail ?: return@LaunchedEffect
        if (knowledgeHighlights.isNotEmpty()) return@LaunchedEffect
        val owner = runCatching { container.settings.localDataOwnerScope }.getOrNull().orEmpty()
        if (owner.isBlank()) return@LaunchedEffect
        val cached = withContext(Dispatchers.IO) {
            runCatching {
                NoteEnhancementFiles.load(NoteEnhancementFiles.directory(context, owner, jobId))
            }.getOrNull()
        } ?: return@LaunchedEffect
        if (knowledgeHighlights.isEmpty()) {
            val revision = noteTextRevision(currentNote.minutesMarkdown)
            knowledgeHighlights = cached.highlights.map {
                it.copy(stale = it.stale || it.revision != revision)
            }
        }
    }

    fun download(file: NoteFile) {
        if (downloading != null) return
        downloading = file.name
        scope.launch {
            try {
                val bytes = container.api.downloadNoteFile(jobId, file.name)
                val dir = context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS)
                    ?: File(context.filesDir, "downloads")
                dir.mkdirs()
                val target = File(dir, file.name)
                target.writeBytes(bytes)
                val result = snackbarHostState.showSnackbar(
                    message = "已保存 ${file.name}（${formatBytes(bytes.size.toLong())}）",
                    actionLabel = "分享",
                    withDismissAction = true,
                )
                if (result == SnackbarResult.ActionPerformed) {
                    shareFile(context, target)
                }
            } catch (e: Exception) {
                snackbarHostState.showSnackbar(e.message ?: "下载失败")
            } finally {
                downloading = null
            }
        }
    }

    Box(modifier = Modifier.fillMaxSize()) {
        Column(modifier = Modifier.fillMaxSize()) {
            Row(
                modifier = Modifier
                    .widthIn(max = 840.dp)
                    .fillMaxWidth()
                    .align(Alignment.CenterHorizontally)
                    .padding(horizontal = 8.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = onBack) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
                }
                if (cutaway) {
                    CutawayCaption("PLATE 02 / NOTE", Modifier.weight(1f))
                    if (detail != null) TextButton(onClick = { reloadKey++ }) { Text("重读") }
                } else {
                    Text(
                        detail?.let { note -> note.topic.ifBlank { note.title.ifBlank { "笔记详情" } } } ?: "笔记详情",
                        modifier = Modifier.weight(1f),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                    )
                    if (detail != null) TextButton(onClick = { reloadKey++ }) { Text("刷新") }
                }
            }
            if (cutaway) CutawayRule(Modifier.widthIn(max = 840.dp).fillMaxWidth().align(Alignment.CenterHorizontally))

            when {
                loading -> Box(
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.Center,
                ) {
                    CircularProgressIndicator()
                }

                error != null -> Column(
                    modifier = Modifier
                        .widthIn(max = 840.dp)
                        .fillMaxSize()
                        .align(Alignment.CenterHorizontally)
                        .padding(24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                ) {
                    if (cutaway) {
                        CutawayCaption("SPECIMEN / READ ERROR", color = MaterialTheme.colorScheme.error)
                        Text(
                            error.orEmpty(),
                            modifier = Modifier.fillMaxWidth().padding(vertical = 10.dp),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                    } else Surface(
                        color = MaterialTheme.colorScheme.errorContainer,
                        shape = AdaptiveShape(RoundedCornerShape(18.dp)),
                    ) {
                        Text(
                            error.orEmpty(),
                            modifier = Modifier.fillMaxWidth().padding(16.dp),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onErrorContainer,
                        )
                    }
                    Spacer(Modifier.size(8.dp))
                    TextButton(onClick = { reloadKey += 1 }) { Text(if (cutaway) "重新读取" else "重试") }
                }

                detail != null -> {
                    val note = detail!!
                    val markwon = remember {
                        Markwon.builder(context)
                            .usePlugin(TablePlugin.create(context))
                            .build()
                    }
                    val textColor = MaterialTheme.colorScheme.onSurface.toArgb()
                    LazyColumn(
                        modifier = Modifier
                            .widthIn(max = 840.dp)
                            .fillMaxWidth()
                            .fillMaxHeight()
                            .align(Alignment.CenterHorizontally),
                        contentPadding = PaddingValues(start = 18.dp, end = 18.dp, top = 6.dp, bottom = 36.dp),
                        verticalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        item {
                            if (cutaway) {
                                Column(
                                    modifier = Modifier.fillMaxWidth().padding(vertical = 14.dp),
                                    verticalArrangement = Arrangement.spacedBy(11.dp),
                                ) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        CutawayCaption("FIG. 02  /  ${typeLabel(note.contentType)}")
                                        if (note.summaryStatus != "ready") {
                                            Text(
                                                " · " +
                                                if (note.summaryStatus == "pending") "待整理" else "仅转写",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            )
                                        }
                                        Spacer(Modifier.weight(1f))
                                        Text(
                                            formatIsoDate(note.createdAt),
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                    Text(
                                        note.topic.ifBlank { note.title.ifBlank { "未命名" } },
                                        style = MaterialTheme.typography.headlineLarge,
                                        color = MaterialTheme.colorScheme.onBackground,
                                    )
                                    CutawaySpectrum(Modifier.padding(top = 2.dp, bottom = 3.dp))
                                    val duration = formatSeconds(note.durationS)
                                    if (duration.isNotBlank()) {
                                        Text(
                                            duration,
                                            style = MaterialTheme.typography.labelMedium,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                    if (note.summary.isNotBlank()) {
                                        CutawayRule()
                                        Text(
                                            note.summary,
                                            style = MaterialTheme.typography.bodyMedium,
                                            color = MaterialTheme.colorScheme.onSurface,
                                        )
                                    }
                                }
                            } else {
                                Surface(
                                    color = MaterialTheme.colorScheme.primaryContainer,
                                    shape = AdaptiveShape(RoundedCornerShape(24.dp)),
                                ) {
                                    Column(
                                        modifier = Modifier.fillMaxWidth().padding(20.dp),
                                        verticalArrangement = Arrangement.spacedBy(9.dp),
                                    ) {
                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                            TypeBadge(note.contentType)
                                            if (note.summaryStatus != "ready") {
                                                Spacer(Modifier.size(8.dp))
                                                Text(
                                                    if (note.summaryStatus == "pending") "待整理" else "仅转写",
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                                                )
                                            }
                                            Spacer(Modifier.weight(1f))
                                            Text(
                                                formatIsoDate(note.createdAt),
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.78f),
                                            )
                                        }
                                        Text(
                                            note.topic.ifBlank { note.title.ifBlank { "未命名" } },
                                            style = MaterialTheme.typography.headlineMedium,
                                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                                        )
                                        val duration = formatSeconds(note.durationS)
                                        if (duration.isNotBlank()) {
                                            Text(
                                                duration,
                                                style = MaterialTheme.typography.labelMedium,
                                                color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.78f),
                                            )
                                        }
                                        if (note.summary.isNotBlank()) {
                                            HorizontalDivider(color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.18f))
                                            Text(
                                                note.summary,
                                                style = MaterialTheme.typography.bodyMedium,
                                                color = MaterialTheme.colorScheme.onPrimaryContainer,
                                            )
                                        }
                                    }
                                }
                            }
                        }

                        if (stale) {
                            item {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(
                                        if (cutaway) "缓存副本 · 网络未更新" else "网络较慢，当前显示上次缓存",
                                        modifier = Modifier.weight(1f),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                    TextButton(onClick = { reloadKey += 1 }) { Text("刷新") }
                                }
                            }
                        }

                        if (cutaway) {
                            item { CutawayCaption("01 / TRANSCRIPT") }
                        }

                        item {
                            Card(
                                colors = CardDefaults.cardColors(
                                    containerColor = MaterialTheme.colorScheme.surface
                                ),
                                shape = AdaptiveShape(RoundedCornerShape(22.dp)),
                                elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
                            ) {
                                if (note.minutesMarkdown.isBlank()) {
                                    Text(
                                        "这条笔记暂无正文",
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.padding(16.dp),
                                    )
                                } else {
                                    AndroidView(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(horizontal = 18.dp, vertical = 18.dp),
                                        factory = { ctx ->
                                            TextView(ctx).apply {
                                                setTextIsSelectable(true)
                                                textSize = 15f
                                                setLineSpacing(4f, 1f)
                                                setTextColor(textColor)
                                                markwon.setMarkdown(this, note.minutesMarkdown)
                                                installKnowledgeSelection(
                                                    this,
                                                    onSelect = { selectedKnowledgeQuote = it },
                                                    onHighlightTap = { openAskHighlight(it) },
                                                )
                                                applyKnowledgeHighlights(this, markwon, note.minutesMarkdown, knowledgeHighlights, knowledgeColor)
                                            }
                                        },
                                        update = { view ->
                                            val renderKey = listOf(note.minutesMarkdown, knowledgeHighlights, textColor, knowledgeColor, markwon)
                                            if (view.tag != renderKey) {
                                                view.tag = renderKey
                                                view.setTextColor(textColor)
                                                markwon.setMarkdown(view, note.minutesMarkdown)
                                                applyKnowledgeHighlights(view, markwon, note.minutesMarkdown, knowledgeHighlights, knowledgeColor)
                                            }
                                        },
                                    )
                                }
                            }
                        }

                        item {
                            NoteKnowledgePanel(
                                note = note,
                                selectedQuote = selectedKnowledgeQuote,
                                onSelectionConsumed = { selectedKnowledgeQuote = "" },
                                onAskHighlight = { openAskHighlight(it) },
                                draftSyncKey = panelDraftSync,
                                historyRefreshKey = panelHistoryRefresh,
                                onHighlightsChanged = { knowledgeHighlights = it },
                            )
                        }

                        if (note.recordingId.isNotBlank()) {
                            item {
                                RecordingTaskBackfillCard(
                                    recordingId = note.recordingId,
                                    api = container.api,
                                    snackbarHostState = snackbarHostState,
                                )
                            }
                        }

                        if (note.files.isNotEmpty()) {
                            item {
                                Text(
                                    if (cutaway) "03 / 资料附件" else "资料附件",
                                    style = if (cutaway) MaterialTheme.typography.titleSmall else MaterialTheme.typography.headlineSmall,
                                    modifier = Modifier.padding(top = 4.dp),
                                )
                            }
                            item {
                                Card(
                                    colors = CardDefaults.cardColors(
                                        containerColor = MaterialTheme.colorScheme.surface
                                    ),
                                    shape = AdaptiveShape(RoundedCornerShape(18.dp)),
                                    elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
                                ) {
                                    Column {
                                        note.files.forEachIndexed { index, file ->
                                            FileRow(
                                                file = file,
                                                downloading = downloading == file.name,
                                                onDownload = { download(file) },
                                            )
                                            if (index < note.files.lastIndex) {
                                                HorizontalDivider()
                                            }
                                        }
                                    }
                                }
                            }
                        }

                        item {
                            Text(
                                "资料保留时间和音频容量以服务器当前设置为准。重要内容请及时下载另存。",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(top = 8.dp),
                            )
                        }
                    }
                }

                else -> Box(
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.Center,
                ) {
                    Text("没有可显示的笔记", color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }

        val askNote = detail
        val askHighlight = knowledgeHighlights.firstOrNull { it.highlightId == askHighlightId && !it.deleted }
        val currentRevision = renderedRevision
        if (askNote != null && askHighlightId.isNotBlank() && askHighlight != null &&
            currentRevision != null && !askHighlight.stale && askHighlight.revision == currentRevision
        ) {
            NoteAiAskOverlay(
                note = askNote,
                target = NoteAiAskTarget(askHighlight.highlightId, askHighlight.quote, askHighlight.revision),
                renderedRevision = currentRevision,
                onDismiss = {
                    askHighlightId = ""
                    panelDraftSync++
                },
                onDraftUpdated = { panelDraftSync++ },
                onAnswerSettled = {
                    panelDraftSync++
                    panelHistoryRefresh++
                },
            )
        }

        SnackbarHost(
            hostState = snackbarHostState,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(16.dp),
        )
    }
}

@Composable
private fun FileRow(file: NoteFile, downloading: Boolean, onDownload: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 16.dp, end = 8.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(friendlyFileName(file.name), style = MaterialTheme.typography.bodyMedium)
            Text(
                "${file.name} · ${formatBytes(file.sizeBytes)}",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (downloading) {
            CircularProgressIndicator(
                modifier = Modifier
                    .padding(12.dp)
                    .size(18.dp),
                strokeWidth = 2.dp,
            )
        } else {
            IconButton(onClick = onDownload) {
                Icon(Icons.Filled.Download, contentDescription = "下载")
            }
        }
    }
}

private fun friendlyFileName(name: String): String = when (name) {
    "minutes.md" -> "纪要全文"
    "transcript.md" -> "完整转写（Markdown）"
    "transcript.txt" -> "完整转写（纯文本）"
    "transcript.srt" -> "字幕（SRT）"
    "transcript.json" -> "转写数据（JSON）"
    "meta.json" -> "元数据"
    else -> name
}

private fun mimeType(name: String): String = when {
    name.endsWith(".md") -> "text/markdown"
    name.endsWith(".json") -> "application/json"
    name.endsWith(".srt") || name.endsWith(".txt") -> "text/plain"
    else -> "application/octet-stream"
}

private fun shareFile(context: Context, file: File) {
    val uri = FileProvider.getUriForFile(context, "${context.packageName}.files", file)
    val intent = Intent(Intent.ACTION_SEND).apply {
        type = mimeType(file.name)
        putExtra(Intent.EXTRA_STREAM, uri)
        putExtra(Intent.EXTRA_SUBJECT, file.name)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    runCatching {
        context.startActivity(
            Intent.createChooser(intent, "分享 ${file.name}")
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
    }
}

private fun installKnowledgeSelection(
    view: TextView,
    onSelect: (String) -> Unit,
    onHighlightTap: (String) -> Unit,
) {
    val actionId = 0x6e07
    view.customSelectionActionModeCallback = object : ActionMode.Callback {
        override fun onCreateActionMode(mode: ActionMode, menu: Menu): Boolean = true
        override fun onPrepareActionMode(mode: ActionMode, menu: Menu): Boolean {
            if (menu.findItem(actionId) == null) menu.add(0, actionId, 10, "添加知识点")
            return true
        }
        override fun onActionItemClicked(mode: ActionMode, item: MenuItem): Boolean {
            if (item.itemId != actionId) return false
            val start = minOf(view.selectionStart, view.selectionEnd)
            val end = maxOf(view.selectionStart, view.selectionEnd)
            if (start >= 0 && end > start && end <= view.text.length) onSelect(view.text.subSequence(start, end).toString())
            mode.finish()
            return true
        }
        override fun onDestroyActionMode(mode: ActionMode) = Unit
    }

    var pressedSpan: KnowledgeHighlightClickSpan? = null
    var downX = 0f
    var downY = 0f
    var downAt = 0L
    val touchSlop = ViewConfiguration.get(view.context).scaledTouchSlop
    view.setOnTouchListener { _, event ->
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = event.x
                downY = event.y
                downAt = event.eventTime
                pressedSpan = textOffsetAt(view, event.x, event.y)?.let { highlightSpanAt(view, it) }
                false
            }
            MotionEvent.ACTION_MOVE -> {
                if (kotlin.math.abs(event.x - downX) > touchSlop || kotlin.math.abs(event.y - downY) > touchSlop) {
                    pressedSpan = null
                }
                false
            }
            MotionEvent.ACTION_UP -> {
                val upOffset = textOffsetAt(view, event.x, event.y)
                val shortTap = event.eventTime - downAt < ViewConfiguration.getLongPressTimeout()
                val withinSlop = kotlin.math.abs(event.x - downX) <= touchSlop && kotlin.math.abs(event.y - downY) <= touchSlop
                // Accept a tap that starts or ends inside the same highlighted span; micro-misses at edges were silent.
                val candidate = pressedSpan ?: if (shortTap && withinSlop && upOffset != null) highlightSpanAt(view, upOffset) else null
                pressedSpan = null
                if (candidate != null && shortTap && withinSlop) {
                    val text = view.text as? Spannable
                    val start = text?.getSpanStart(candidate) ?: -1
                    val end = text?.getSpanEnd(candidate) ?: -1
                    if (start >= 0 && upOffset != null && upOffset in start until end) {
                        onHighlightTap(candidate.highlightId)
                        true
                    } else false
                } else false
            }
            MotionEvent.ACTION_CANCEL -> {
                pressedSpan = null
                false
            }
            else -> false
        }
    }
}

private fun highlightSpanAt(view: TextView, offset: Int): KnowledgeHighlightClickSpan? {
    val text = view.text as? Spannable ?: return null
    return text.getSpans(0, text.length, KnowledgeHighlightClickSpan::class.java)
        .firstOrNull { offset >= text.getSpanStart(it) && offset < text.getSpanEnd(it) }
}

private class KnowledgeHighlightClickSpan(val highlightId: String) : CharacterStyle() {
    override fun updateDrawState(tp: TextPaint) { tp.isUnderlineText = false }
}

private fun textOffsetAt(view: TextView, x: Float, y: Float): Int? {
    val layout = view.layout ?: return null
    if (layout.lineCount == 0) return null
    val lineY = (y - view.totalPaddingTop + view.scrollY).toInt().coerceIn(0, layout.height.coerceAtLeast(1) - 1)
    val line = layout.getLineForVertical(lineY)
    val lineX = x - view.totalPaddingLeft + view.scrollX
    return layout.getOffsetForHorizontal(line, lineX).coerceIn(0, view.text.length)
}

private fun applyKnowledgeHighlights(view: TextView, markwon: Markwon, raw: String, highlights: List<NoteHighlight>, color: Int) {
    val displayed = view.text as? Spannable ?: return
    highlights.filter { !it.deleted && !it.stale }.forEach { highlight ->
        val shownQuote = markwon.toMarkdown(highlight.quote).toString().trim()
        if (shownQuote.isBlank()) return@forEach
        val range = mapKnowledgeHighlightRange(raw, displayed.toString(), highlight, shownQuote) ?: return@forEach
        displayed.setSpan(BackgroundColorSpan(color), range.first, range.second, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
        displayed.setSpan(KnowledgeHighlightClickSpan(highlight.highlightId), range.first, range.second, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
    }
}

internal fun mapKnowledgeHighlightRange(
    raw: String,
    displayed: String,
    highlight: NoteHighlight,
    shownQuote: String,
): Pair<Int, Int>? {
    if (shownQuote.isBlank()) return null
    val rawStart = noteUtf16Offset(raw, highlight.start)
    val rawEnd = noteUtf16Offset(raw, highlight.end)
    if (rawStart >= rawEnd || raw.substring(rawStart, rawEnd) != highlight.quote) return null
    val rawOccurrences = findNoteQuotePositions(raw, highlight.quote, limit = Int.MAX_VALUE)
    val shownOccurrences = findNoteQuotePositions(displayed, shownQuote, limit = Int.MAX_VALUE)
    val occurrence = rawOccurrences.indexOf(rawStart)
    // Markdown can alter occurrence counts; do not bind an ambiguous visible span to a knowledge point.
    if (occurrence < 0 || rawOccurrences.size != shownOccurrences.size) return null
    val start = shownOccurrences[occurrence]
    return start to (start + shownQuote.length)
}
