package com.meetingnotes.app.ui

import com.meetingnotes.app.ui.theme.AdaptiveShape

import android.graphics.BitmapFactory
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import com.meetingnotes.app.MeetingApp
import com.meetingnotes.app.data.NoteDetail
import com.meetingnotes.app.data.NoteEnhancementFiles
import com.meetingnotes.app.data.NoteEnhancementTransport
import com.meetingnotes.app.data.NoteEnhancements
import com.meetingnotes.app.data.NoteHighlight
import com.meetingnotes.app.data.NoteLearningDraft
import com.meetingnotes.app.data.NoteQuestionHistoryItem
import com.meetingnotes.app.data.NoteQuestionHistoryPage
import com.meetingnotes.app.data.findNoteQuotePositions
import com.meetingnotes.app.data.noteTextRevision
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.util.UUID

@Composable
fun NoteKnowledgePanel(note: NoteDetail, selectedQuote: String = "",
                       onSelectionConsumed: () -> Unit = {},
                       tappedHighlightId: String = "",
                       onTappedHighlightConsumed: () -> Unit = {},
                       onHighlightsChanged: (List<NoteHighlight>) -> Unit = {}) {
    val context = LocalContext.current
    val settings = (context.applicationContext as MeetingApp).container.settings
    val owner = settings.localDataOwnerScope
    val scope = rememberCoroutineScope()
    val directory = remember(owner, note.jobId) { runCatching { NoteEnhancementFiles.directory(context, owner, note.jobId) }.getOrNull() }
    val transport = remember(owner, note.jobId, settings.isPaired, settings.deviceId, settings.token) { runCatching { NoteEnhancementTransport(settings) }.getOrNull() }
    val initial = remember(directory) { runCatching { directory?.let { NoteEnhancementFiles.load(it) } } }
    val initialDraft = remember(directory) { runCatching { directory?.let { NoteEnhancementFiles.loadDraft(it) } ?: NoteLearningDraft() } }
    var data by remember(owner, note.jobId) { mutableStateOf(initial.getOrNull()) }
    var draft by remember(owner, note.jobId) { mutableStateOf(initialDraft.getOrDefault(NoteLearningDraft())) }
    val cacheHealthy = initial.isSuccess && initialDraft.isSuccess && directory != null
    var error by remember(owner, note.jobId) { mutableStateOf<String?>(if (cacheHealthy) null else "学习缓存或草稿无法读取，原文件已保留，请先检查存储") }
    var busy by remember(owner, note.jobId) { mutableStateOf(false) }
    var addDialog by remember(owner, note.jobId) { mutableStateOf(false) }
    var highlightActionId by remember(owner, note.jobId) { mutableStateOf("") }
    var questionDialogId by remember(owner, note.jobId) { mutableStateOf("") }
    var streamingAnswer by remember(owner, note.jobId) { mutableStateOf<String?>(null) }
    var refresh by remember { mutableStateOf(0) }
    var questionHistoryRefresh by remember(owner, note.jobId) { mutableStateOf(0) }
    var questionHistory by remember(owner, note.jobId) { mutableStateOf<NoteQuestionHistoryPage?>(null) }
    var questionHistoryHighlightId by remember(owner, note.jobId) { mutableStateOf("") }
    var questionHistoryGeneration by remember(owner, note.jobId) { mutableStateOf(0) }
    var questionHistoryLoading by remember(owner, note.jobId) { mutableStateOf(false) }
    var questionHistoryLoadingMore by remember(owner, note.jobId) { mutableStateOf(false) }
    var questionHistoryError by remember(owner, note.jobId) { mutableStateOf<String?>(null) }
    var preview by remember(owner, note.jobId) { mutableStateOf<String?>(null) }
    var selectedPosition by remember(owner, note.jobId) { mutableStateOf<Int?>(null) }
    val renderedRevision = remember(note.minutesMarkdown) { noteTextRevision(note.minutesMarkdown) }
    val displayedHighlights = data?.highlights.orEmpty().map { it.copy(stale = it.stale || it.revision != renderedRevision) }
    val selected = displayedHighlights.firstOrNull { it.highlightId == draft.highlightId && !it.deleted }

    fun updateDraft(value: NoteLearningDraft): Boolean {
        draft = value
        if (cacheHealthy && transport != null) {
            return runCatching { transport.withCurrentSession { NoteEnhancementFiles.saveDraft(directory, value) } }
                .onFailure { error = "草稿未能保存，请保留当前页面后重试" }.isSuccess
        }
        return false
    }

    fun openHighlightActions(highlightId: String) {
        val highlight = displayedHighlights.firstOrNull { it.highlightId == highlightId && !it.deleted }
        if (highlight == null || highlight.stale || highlight.revision != renderedRevision) {
            error = "原选区已失效，请刷新后重新定位知识点"
            return
        }
        val sameHighlight = draft.highlightId == highlightId
        updateDraft(draft.copy(
            highlightId = highlight.highlightId,
            revision = highlight.revision,
            question = if (sameHighlight) draft.question else "",
            requestId = UUID.randomUUID().toString(),
            answer = if (sameHighlight) draft.answer else null,
        ))
        highlightActionId = highlightId
    }

    fun openQuestionDialog(highlightId: String) {
        val highlight = displayedHighlights.firstOrNull { it.highlightId == highlightId && !it.deleted }
        if (highlight == null || highlight.stale || highlight.revision != renderedRevision) {
            error = "原选区已失效，请刷新后重新定位知识点"
            return
        }
        val sameHighlight = draft.highlightId == highlightId
        updateDraft(draft.copy(
            highlightId = highlight.highlightId,
            revision = highlight.revision,
            question = if (sameHighlight) draft.question else "",
            requestId = UUID.randomUUID().toString(),
            answer = if (sameHighlight) draft.answer else null,
        ))
        highlightActionId = ""
        streamingAnswer = null
        questionDialogId = highlightId
    }

    suspend fun reload(generate: Boolean = true) {
        val active = transport ?: throw IOException("请登录后同步知识点，离线时仍可阅读已缓存内容")
        var fresh = active.load(note.jobId)
        if (generate && fresh.aiAvailable && fresh.generationState in setOf("not_started", "partial")) {
            active.withCurrentSession { data = fresh }
            active.generate(note.jobId, fresh.revision)
            fresh = active.load(note.jobId)
        }
        val removedImages = data?.photos.orEmpty().map { it.imageId }.toSet() - fresh.photos.map { it.imageId }.toSet()
        active.withCurrentSession {
            if (directory != null) {
                removedImages.filter { it.matches(Regex("img_[A-Za-z0-9_-]{8,80}")) }.forEach { imageId ->
                    NoteEnhancementFiles.deleteImage(directory, "$imageId-thumb.jpg")
                    NoteEnhancementFiles.deleteImage(directory, "$imageId-full.jpg")
                }
            }
            if (preview in removedImages) preview = null
            data = fresh
            onHighlightsChanged(fresh.highlights.map { it.copy(stale = it.stale || it.revision != renderedRevision) })
            if (cacheHealthy) NoteEnhancementFiles.save(directory, fresh)
        }
    }

    LaunchedEffect(owner, note.jobId, transport, refresh, note.minutesMarkdown) {
        try { reload(); if (cacheHealthy) error = null }
        catch (e: CancellationException) { throw e }
        catch (e: Exception) { error = e.message ?: "学习资料加载未完成" }
    }
    LaunchedEffect(owner, note.jobId, draft.highlightId, data?.revision, renderedRevision, transport, questionHistoryRefresh) {
        questionHistoryGeneration += 1
        val generation = questionHistoryGeneration
        val highlightId = draft.highlightId
        questionHistoryHighlightId = highlightId
        questionHistory = null
        questionHistoryError = null
        questionHistoryLoadingMore = false
        if (highlightId.isBlank()) {
            questionHistoryLoading = false
            return@LaunchedEffect
        }
        questionHistoryLoading = true
        try {
            val active = transport ?: throw IOException("请联网后读取历史提问")
            val loaded = active.loadQuestionHistory(note.jobId, highlightId)
            if (loaded.items.any { it.highlightId != highlightId }) throw IOException("历史记录与当前知识点不匹配")
            active.withCurrentSession {
                if (questionHistoryGeneration == generation && questionHistoryHighlightId == highlightId) questionHistory = loaded
            }
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) {
            if (questionHistoryGeneration == generation && questionHistoryHighlightId == highlightId)
                questionHistoryError = e.message ?: "历史提问加载未完成"
        } finally {
            if (questionHistoryGeneration == generation && questionHistoryHighlightId == highlightId) questionHistoryLoading = false
        }
    }
    LaunchedEffect(data, renderedRevision) { onHighlightsChanged(displayedHighlights) }
    LaunchedEffect(selectedQuote) {
        if (selectedQuote.isNotBlank()) {
            updateDraft(draft.copy(manualQuote = selectedQuote.take(1000)))
            addDialog = true
            onSelectionConsumed()
        }
    }
    LaunchedEffect(tappedHighlightId) {
        if (tappedHighlightId.isNotBlank()) {
            openHighlightActions(tappedHighlightId)
            onTappedHighlightConsumed()
        }
    }

    fun action(block: suspend () -> Unit) {
        if (busy || !cacheHealthy) return
        busy = true
        scope.launch {
            try { block(); error = null }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) { error = e.message ?: "操作未完成，原内容已保留" }
            finally { busy = false }
        }
    }

    fun loadMoreQuestions(highlightId: String) {
        if (questionHistoryLoadingMore) return
        val current = questionHistory?.takeIf { questionHistoryHighlightId == highlightId } ?: return
        val cursor = current.nextCursor?.takeIf { it.isNotBlank() } ?: return
        val active = transport ?: run { questionHistoryError = "请联网后读取更多历史提问"; return }
        val generation = questionHistoryGeneration
        questionHistoryLoadingMore = true
        scope.launch {
            try {
                val more = active.loadQuestionHistory(note.jobId, highlightId, cursor = cursor)
                if (more.items.any { it.highlightId != highlightId }) throw IOException("历史记录与当前知识点不匹配")
                if (more.hasMore && (more.nextCursor.isNullOrBlank() || more.nextCursor == cursor))
                    throw IOException("历史记录翻页未推进，请刷新后重试")
                active.withCurrentSession {
                    if (questionHistoryGeneration != generation || questionHistoryHighlightId != highlightId) return@withCurrentSession
                    val latest = questionHistory ?: return@withCurrentSession
                    val existingIds = latest.items.map { it.questionId }.toSet()
                    questionHistory = latest.copy(
                        currentRevision = more.currentRevision,
                        highlightDeleted = more.highlightDeleted,
                        items = latest.items + more.items.filterNot { it.questionId in existingIds },
                        hasMore = more.hasMore,
                        nextCursor = more.nextCursor,
                    )
                    questionHistoryError = null
                }
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                if (questionHistoryGeneration == generation && questionHistoryHighlightId == highlightId)
                    questionHistoryError = e.message ?: "更多历史提问加载未完成"
            }
            finally {
                if (questionHistoryGeneration == generation && questionHistoryHighlightId == highlightId) questionHistoryLoadingMore = false
            }
        }
    }

    fun uploadPending() = action {
        val active = transport ?: throw IOException("连接不可用，照片已保留")
        val pendingDirectory = directory ?: throw IOException("待上传图片目录不可用")
        val pendingName = draft.pendingPhotoFile
        if (!pendingName.matches(Regex("pending-[a-f0-9-]+[.]img")))
            throw IOException("待上传图片不可用，请重新选择")
        val bytes = withContext(Dispatchers.IO) { active.withCurrentSession {
            NoteEnhancementFiles.loadPending(pendingDirectory, pendingName)
        } } ?: throw IOException("待上传图片不可用，请重新选择")
        active.photo(note.jobId, bytes, draft.pendingPhotoUploadId)
        if (updateDraft(draft.copy(pendingPhotoFile = "", pendingPhotoUploadId = ""))) active.withCurrentSession {
            NoteEnhancementFiles.deletePending(pendingDirectory, pendingName)
        }
        reload(generate = false)
    }

    val photoPicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri: Uri? ->
        if (uri != null && directory != null && transport != null && cacheHealthy) action {
            val bytes = withContext(Dispatchers.IO) {
                context.contentResolver.openInputStream(uri)?.use { input ->
                    val output = java.io.ByteArrayOutputStream()
                    val buffer = ByteArray(32 * 1024)
                    while (true) { val count = input.read(buffer); if (count < 0) break
                        if (output.size() + count > 8 * 1024 * 1024) throw IOException("图片超过 8 MiB，请缩小后选择")
                        output.write(buffer, 0, count) }
                    output.toByteArray()
                } ?: throw IOException("图片无法读取")
            }
            val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
            if (options.outWidth <= 0 || options.outHeight <= 0 || options.outWidth.toLong() * options.outHeight > 20_000_000)
                throw IOException("图片无法识别或超过 2000 万像素")
            val name = "pending-${UUID.randomUUID()}.img"
            transport.withCurrentSession { NoteEnhancementFiles.savePending(directory, name, bytes) }
            val old = draft.pendingPhotoFile
            val uploadId = UUID.randomUUID().toString()
            if (!updateDraft(draft.copy(pendingPhotoFile = name, pendingPhotoUploadId = uploadId))) throw IOException("照片尚未可靠保存，已保留本机文件")
            if (old.matches(Regex("pending-[a-f0-9-]+[.]img"))) transport.withCurrentSession { NoteEnhancementFiles.deletePending(directory, old) }
            try {
                transport.photo(note.jobId, bytes, uploadId)
                if (updateDraft(draft.copy(pendingPhotoFile = "", pendingPhotoUploadId = ""))) transport.withCurrentSession { NoteEnhancementFiles.deletePending(directory, name) }
                reload(generate = false)
            } catch (e: Exception) { error = e.message; throw e }
        }
    }

    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text("知识点与照片", style = MaterialTheme.typography.titleMedium)
                TextButton(onClick = { refresh++; questionHistoryRefresh++ }, enabled = !busy) { Text("刷新") }
            }
            Text("长按正文选取后可添加知识点；问题仅围绕当前选中内容。", style = MaterialTheme.typography.bodySmall)
            if (busy || (data == null && error == null)) LinearProgressIndicator(Modifier.fillMaxWidth())
            error?.let {
                Surface(color = MaterialTheme.colorScheme.errorContainer, shape = AdaptiveShape(RoundedCornerShape(14.dp))) {
                    Text(it, modifier = Modifier.fillMaxWidth().padding(12.dp), color = MaterialTheme.colorScheme.onErrorContainer,
                        style = MaterialTheme.typography.bodyMedium)
                }
            }
            if (data != null && data?.aiAvailable != true) {
                Surface(color = MaterialTheme.colorScheme.surfaceVariant, shape = AdaptiveShape(RoundedCornerShape(14.dp))) {
                    Text("AI 尚未配置。手动高亮和照片仍可使用；提问会保留在本机。",
                        modifier = Modifier.fillMaxWidth().padding(12.dp), style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            if (data?.generationState == "uncertain") {
                Surface(color = MaterialTheme.colorScheme.tertiaryContainer, shape = AdaptiveShape(RoundedCornerShape(14.dp))) {
                    Text("自动识别结果尚不确定，已保留记录，未重复提交。",
                        modifier = Modifier.fillMaxWidth().padding(12.dp), style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onTertiaryContainer)
                }
            }
            if (data != null && data?.revision != renderedRevision) {
                Surface(color = MaterialTheme.colorScheme.errorContainer, shape = AdaptiveShape(RoundedCornerShape(14.dp))) {
                    Text("正文与知识点修订不同，请先刷新整条笔记。",
                        modifier = Modifier.fillMaxWidth().padding(12.dp), style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onErrorContainer)
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                Button(onClick = { addDialog = true }, enabled = !busy && cacheHealthy, modifier = Modifier.weight(1f).heightIn(min = 48.dp)) { Text("添加知识点") }
                OutlinedButton(onClick = { photoPicker.launch("image/*") }, enabled = !busy && cacheHealthy && draft.pendingPhotoFile.isBlank(), modifier = Modifier.weight(1f).heightIn(min = 48.dp)) { Text("添加照片") }
            }
            if (data != null && displayedHighlights.none { !it.deleted }) {
                Surface(color = MaterialTheme.colorScheme.surfaceVariant, shape = AdaptiveShape(RoundedCornerShape(14.dp))) {
                    Text("还没有知识点。可以从正文选中一段，或手动添加原文选区。",
                        modifier = Modifier.fillMaxWidth().padding(12.dp), style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            displayedHighlights.filterNot { it.deleted }.forEach { highlight ->
                Card(colors = CardDefaults.cardColors(containerColor = if (highlight.highlightId == draft.highlightId) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.secondaryContainer)) {
                    Column(Modifier.fillMaxWidth().clickable(enabled = !busy, role = Role.Button) {
                        openHighlightActions(highlight.highlightId)
                    }.padding(12.dp)) {
                        Text(highlight.quote, style = MaterialTheme.typography.bodyMedium)
                        Text(if (highlight.stale) "原文已更新，需重新定位" else if (highlight.source == "ai") "AI 识别 · 点选提问" else "手动高亮 · 点选提问", style = MaterialTheme.typography.labelSmall)
                        TextButton(onClick = { action {
                            (transport ?: throw IOException("请联网后移除")).deleteHighlight(note.jobId, highlight.highlightId)
                            // Keep the selected ID so its server-backed history remains readable after removal.
                            if (draft.highlightId == highlight.highlightId) updateDraft(draft.copy(answer = null))
                            if (draft.highlightId == highlight.highlightId) questionHistoryRefresh++
                            reload(generate = false)
                        } }, enabled = !busy) { Text("移除高亮") }
                    }
                }
            }
            if (draft.highlightId.isNotBlank()) {
                Text(if (selected == null || selected.stale) "原选区已失效，请刷新并重新定位" else "已选知识点：点按正文高亮或下方卡片可提问", style = MaterialTheme.typography.labelLarge)
                Column(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    Text("历史提问", style = MaterialTheme.typography.titleSmall)
                    Text("仅显示当前知识点的服务器记录；原文修订后，旧回答会标为历史。", style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                    val history = questionHistory.takeIf { questionHistoryHighlightId == draft.highlightId }
                    if (questionHistoryLoading && history == null) LinearProgressIndicator(Modifier.fillMaxWidth())
                    questionHistoryError?.let { message ->
                        Surface(color = MaterialTheme.colorScheme.errorContainer, shape = AdaptiveShape(RoundedCornerShape(14.dp))) {
                            Text(message, modifier = Modifier.fillMaxWidth().padding(12.dp),
                                color = MaterialTheme.colorScheme.onErrorContainer, style = MaterialTheme.typography.bodySmall)
                        }
                        TextButton(onClick = { questionHistoryRefresh++ }, enabled = !questionHistoryLoading) { Text("重试读取历史") }
                    }
                    history?.let { page ->
                        if (page.highlightDeleted) {
                            Surface(color = MaterialTheme.colorScheme.tertiaryContainer, shape = AdaptiveShape(RoundedCornerShape(14.dp))) {
                                Text("此知识点已移除，以下内容仅供查看。", modifier = Modifier.fillMaxWidth().padding(12.dp),
                                    color = MaterialTheme.colorScheme.onTertiaryContainer, style = MaterialTheme.typography.bodySmall)
                            }
                        }
                        if (page.currentRevision != renderedRevision || page.currentRevision != data?.revision) {
                            Surface(color = MaterialTheme.colorScheme.tertiaryContainer, shape = AdaptiveShape(RoundedCornerShape(14.dp))) {
                                Text("服务器原文修订与当前页面不同，历史答案可能已过期。", modifier = Modifier.fillMaxWidth().padding(12.dp),
                                    color = MaterialTheme.colorScheme.onTertiaryContainer, style = MaterialTheme.typography.bodySmall)
                            }
                        }
                        if (page.items.isEmpty() && !questionHistoryLoading) {
                            Text("这个知识点还没有服务器保存的提问。", style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        page.items.forEach { item ->
                            QuestionHistoryCard(
                                item = item,
                                page = page,
                                renderedRevision = renderedRevision,
                                loadedNoteRevision = data?.revision.orEmpty(),
                            )
                        }
                        if (page.hasMore) {
                            OutlinedButton(onClick = { draft.highlightId.takeIf { it.isNotBlank() }?.let(::loadMoreQuestions) },
                                enabled = !questionHistoryLoadingMore && !questionHistoryLoading && draft.highlightId.isNotBlank(),
                                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                                if (questionHistoryLoadingMore) LinearProgressIndicator(Modifier.fillMaxWidth())
                                else Text("加载更早的提问")
                            }
                        }
                    }
                }
            }
            if (draft.pendingPhotoFile.isNotBlank()) {
                Text("有一张照片待上传，已保存在本机。", style = MaterialTheme.typography.bodySmall)
                Row {
                    TextButton(onClick = { uploadPending() }, enabled = !busy) { Text("重试上传") }
                    TextButton(onClick = {
                        val old = draft.pendingPhotoFile
                        val saved = updateDraft(draft.copy(pendingPhotoFile = "", pendingPhotoUploadId = ""))
                        if (saved && directory != null && old.matches(Regex("pending-[a-f0-9-]+[.]img")))
                            transport?.withCurrentSession { NoteEnhancementFiles.deletePending(directory, old) }
                    }, enabled = !busy) { Text("移除待上传照片") }
                }
            }
            data?.photos.orEmpty().forEach { photo ->
                PrivateNoteImage(photo.imageId, directory, transport, thumbnail = true, onClick = { preview = photo.imageId })
                TextButton(onClick = { action {
                    val active = transport ?: throw IOException("请联网后移除照片")
                    active.deletePhoto(note.jobId, photo.photoId)
                    if (directory != null) active.withCurrentSession {
                        NoteEnhancementFiles.deleteImage(directory, "${photo.imageId}-thumb.jpg")
                        NoteEnhancementFiles.deleteImage(directory, "${photo.imageId}-full.jpg")
                    }
                    if (preview == photo.imageId) preview = null
                    reload(generate = false)
                } }, enabled = !busy) { Text("移除照片") }
            }
        }
    }

    highlightActionId.takeIf { it.isNotBlank() }?.let { highlightId ->
        val highlight = displayedHighlights.firstOrNull { it.highlightId == highlightId && !it.deleted }
        if (highlight != null) AlertDialog(
            onDismissRequest = { if (!busy) highlightActionId = "" },
            title = { Text("知识点") },
            text = { Text(highlight.quote, maxLines = 5) },
            confirmButton = {
                TextButton(onClick = { openQuestionDialog(highlightId) }, enabled = !busy && !highlight.stale) {
                    Text("问AI")
                }
            },
            dismissButton = { TextButton(onClick = { highlightActionId = "" }, enabled = !busy) { Text("关闭") } },
        )
    }

    questionDialogId.takeIf { it.isNotBlank() }?.let { highlightId ->
        val highlight = displayedHighlights.firstOrNull { it.highlightId == highlightId && !it.deleted }
        if (highlight != null) {
            val answer = draft.answer?.takeIf { draft.highlightId == highlightId && draft.revision == renderedRevision }
            AlertDialog(
                onDismissRequest = { if (!busy) { questionDialogId = ""; streamingAnswer = null } },
                title = { Text("问AI") },
                text = {
                    Column(
                        Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text("围绕当前高亮提问", style = MaterialTheme.typography.bodySmall)
                        Text(highlight.quote, style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 3)
                        OutlinedTextField(
                            value = draft.question,
                            onValueChange = {
                                streamingAnswer = null
                                updateDraft(draft.copy(
                                    question = it.take(600),
                                    requestId = UUID.randomUUID().toString(),
                                    answer = null,
                                ))
                            },
                            label = { Text("输入你的问题") },
                            supportingText = { Text("AI 会先判断问题是否与此知识点相关。") },
                            modifier = Modifier.fillMaxWidth(),
                            minLines = 2,
                            enabled = !busy,
                        )
                        if (busy && streamingAnswer.isNullOrEmpty()) LinearProgressIndicator(Modifier.fillMaxWidth())
                        streamingAnswer?.takeIf { it.isNotBlank() }?.let { live ->
                            Text(live, style = MaterialTheme.typography.bodyMedium)
                        } ?: answer?.takeIf { it.answer.isNotBlank() }?.let { finished ->
                            Text(finished.answer, style = MaterialTheme.typography.bodyMedium)
                        }
                        answer?.citations?.forEach { citation ->
                            Text("原文：$citation", style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        answer?.takeIf { it.answer.isBlank() }?.let { result ->
                            Text(
                                if (result.state == "out_of_scope") "请围绕当前知识点提问" else "回答状态：${result.state}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                },
                confirmButton = {
                    TextButton(
                        onClick = { action {
                            val current = displayedHighlights.firstOrNull {
                                it.highlightId == highlightId && !it.deleted && !it.stale && it.revision == renderedRevision
                            } ?: throw IOException("原选区已失效，请刷新后重新定位知识点")
                            val prepared = draft.copy(
                                highlightId = current.highlightId,
                                revision = current.revision,
                                requestId = draft.requestId.ifBlank { UUID.randomUUID().toString() },
                            )
                            if (prepared.question.isBlank()) throw IOException("请输入问题")
                            if (!updateDraft(prepared)) throw IOException("提问尚未可靠保存，请检查存储后重试")
                            val active = transport ?: throw IOException("连接不可用，提问已保留")
                            streamingAnswer = ""
                            try {
                                val result = active.askStreaming(note.jobId, prepared) { delta ->
                                    withContext(Dispatchers.Main.immediate) {
                                        active.withCurrentSession {
                                            if (questionDialogId == highlightId) {
                                                streamingAnswer = streamingAnswer.orEmpty() + delta
                                            }
                                        }
                                    }
                                }
                                active.withCurrentSession {
                                    if (questionDialogId == highlightId) {
                                        updateDraft(prepared.copy(answer = result))
                                        streamingAnswer = null
                                        questionHistoryRefresh++
                                    }
                                }
                            } catch (e: Exception) {
                                streamingAnswer = null
                                throw e
                            }
                        } },
                        enabled = !busy && draft.question.isNotBlank() && !highlight.stale && data?.revision == renderedRevision,
                    ) { Text(if (busy) "回答中…" else "发送问题") }
                },
                dismissButton = {
                    TextButton(onClick = { questionDialogId = ""; streamingAnswer = null }, enabled = !busy) { Text("关闭") }
                },
            )
        }
    }

    if (addDialog) {
        val positions = findNoteQuotePositions(note.minutesMarkdown, draft.manualQuote)
        val selected = selectedPosition?.takeIf { it in positions } ?: positions.singleOrNull()
        AlertDialog(onDismissRequest = { addDialog = false }, title = { Text("添加知识点") }, text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("从正文选取或粘贴连续原文，最多 500 字。出现多次时请选择准确位置。")
                OutlinedTextField(value = draft.manualQuote, onValueChange = { updateDraft(draft.copy(manualQuote = it.take(1000))); selectedPosition = null }, label = { Text("原文选区") })
                positions.forEach { position ->
                    Text((if (selected == position) "● " else "○ ") + note.minutesMarkdown.substring(maxOf(0, position-24), minOf(note.minutesMarkdown.length, position+draft.manualQuote.length+24)),
                        modifier = Modifier.clickable { selectedPosition = position }.padding(6.dp), style = MaterialTheme.typography.bodySmall)
                }
                if (draft.manualQuote.isNotBlank() && positions.isEmpty()) Text("未找到完全一致的原文，请扩大或重新选取。")
            }
        }, confirmButton = { TextButton(onClick = { action {
            val start = selected ?: throw IOException("请选择原文中的准确位置")
            val current = data ?: throw IOException("请先联网读取笔记修订")
            if (current.revision != renderedRevision) throw IOException("当前正文与服务器修订不同，请先刷新整条笔记")
            (transport ?: throw IOException("连接不可用，选区已保留")).add(note.jobId, current.revision, note.minutesMarkdown, start, start+draft.manualQuote.length)
            updateDraft(draft.copy(manualQuote = "")); addDialog = false; reload(generate = false)
        } }, enabled = !busy && selected != null && data?.revision == renderedRevision) { Text("保存高亮") } },
            dismissButton = { TextButton(onClick = { addDialog = false }) { Text("稍后") } })
    }
    preview?.let { image -> Dialog(onDismissRequest = { preview = null }) {
        Card { Column(Modifier.padding(8.dp)) {
            PrivateNoteImage(image, directory, transport, thumbnail = false, onClick = {})
            TextButton(onClick = { preview = null }) { Text("关闭") }
        } }
    } }
}

@Composable
private fun QuestionHistoryCard(
    item: NoteQuestionHistoryItem,
    page: NoteQuestionHistoryPage,
    renderedRevision: String,
    loadedNoteRevision: String,
) {
    val stale = page.highlightDeleted || item.stale || item.revision != page.currentRevision ||
        page.currentRevision != renderedRevision || (loadedNoteRevision.isNotBlank() && page.currentRevision != loadedNoteRevision)
    val freshness = when {
        page.highlightDeleted -> "知识点已移除"
        stale -> "原文已变化"
        else -> ""
    }
    val resultState = when (item.state) {
        "succeeded" -> "已回答"
        "uncertain" -> "结果不确定，未重复提交"
        "submitting", "reconciling" -> "处理中，未重复提交"
        "out_of_scope" -> "问题超出当前知识点范围"
        "failed" -> "回答未完成"
        "stale" -> "修订不匹配"
        else -> "状态：${item.state}"
    }
    val status = listOf(freshness, resultState).filter { it.isNotBlank() }.joinToString(" · ")
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)) {
        Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("问题", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(item.question, style = MaterialTheme.typography.bodyMedium)
            Text(status, style = MaterialTheme.typography.labelSmall,
                color = if (stale || item.state == "uncertain") MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.onSurfaceVariant)
            if (item.answer.isNotBlank()) Text(item.answer, style = MaterialTheme.typography.bodyMedium)
            item.citations.forEach { Text("原文：$it", style = MaterialTheme.typography.bodySmall) }
        }
    }
}

@Composable
private fun PrivateNoteImage(imageId: String, directory: File?, transport: NoteEnhancementTransport?, thumbnail: Boolean, onClick: () -> Unit) {
    var bytes by remember(imageId, directory, thumbnail) { mutableStateOf<ByteArray?>(null) }
    var failed by remember(imageId, directory, thumbnail) { mutableStateOf(false) }
    var retry by remember { mutableStateOf(0) }
    LaunchedEffect(imageId, directory, transport, thumbnail, retry) {
        if (!imageId.matches(Regex("img_[A-Za-z0-9_-]{8,80}"))) return@LaunchedEffect
        val file = directory?.let { File(it, "${imageId}-${if (thumbnail) "thumb" else "full"}.jpg") }
        bytes = withContext(Dispatchers.IO) { runCatching { if (directory != null && file != null) NoteEnhancementFiles.loadImage(directory, file.name) else null }.getOrNull() }
        try {
            val fresh = transport?.image(imageId, thumbnail) ?: throw IOException()
            bytes = fresh
            if (file != null) transport.withCurrentSession { NoteEnhancementFiles.saveImage(directory, file.name, fresh) }
            failed = false
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { failed = bytes == null }
    }
    val bitmap = remember(bytes) { bytes?.let { BitmapFactory.decodeByteArray(it, 0, it.size)?.asImageBitmap() } }
    if (bitmap != null) Image(bitmap, if (thumbnail) "打开笔记照片预览" else "笔记照片",
        Modifier.fillMaxWidth().heightIn(max = if (thumbnail) 220.dp else 600.dp).clickable(onClick = onClick), contentScale = ContentScale.Fit)
    else if (failed || bytes != null) TextButton(onClick = { retry++ }) { Text("照片暂不可用，点此重试") }
    else Text("正在读取照片…", style = MaterialTheme.typography.bodySmall)
}
