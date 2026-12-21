package com.meetingnotes.app.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.meetingnotes.app.MeetingApp
import com.meetingnotes.app.data.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.UUID

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ArchivesScreen(onBack: () -> Unit, onOpenResource: (ArchiveReference) -> Unit) {
    val context = LocalContext.current
    val container = (context.applicationContext as MeetingApp).container
    val api = remember { OrganizationTransport(container.settings) }
    val cache = remember { OrganizationCache(context, container.settings) }
    val scope = rememberCoroutineScope()
    val owner = remember { container.settings.localDataOwnerScope }
    var archives by remember { mutableStateOf(emptyList<PersonalArchive>()) }
    var selectedId by rememberSaveable { mutableStateOf<String?>(null) }
    val selected = archives.firstOrNull { it.id == selectedId }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    var refresh by remember { mutableIntStateOf(0) }
    var editor by remember { mutableStateOf<PersonalArchive?>(null) }
    var creating by remember { mutableStateOf(false) }
    var title by rememberSaveable { mutableStateOf("") }
    var description by rememberSaveable { mutableStateOf("") }
    var draftId by rememberSaveable { mutableStateOf(UUID.randomUUID().toString()) }
    var deleteConfirm by remember { mutableStateOf(false) }
    var resources by remember { mutableStateOf<List<ArchiveReference>?>(null) }
    var resourceQuery by remember { mutableStateOf("") }
    var kindFilter by remember { mutableStateOf("all") }

    suspend fun persist(items: List<PersonalArchive>) {
        withContext(Dispatchers.IO) { cache.save(owner, items) }
        archives = items
    }
    suspend fun accept(item: PersonalArchive) = persist((archives.filterNot { it.id == item.id } + item).sortedByDescending { it.updatedAt })

    LaunchedEffect(refresh) {
        busy = true
        message = null
        if (archives.isEmpty()) {
            try { archives = withContext(Dispatchers.IO) { cache.load().orEmpty() } }
            catch (_: Exception) { message = "本机档案缓存无法读取，原文件已保留；正在尝试联网恢复。" }
        }
        try { persist(api.archives()) }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (failure: Exception) { message = if (archives.isNotEmpty()) "暂时离线，显示上次同步的档案。编辑需要联网，当前输入会保留。" else failure.message ?: "档案尚未同步，请联网重试" }
        finally { busy = false }
    }

    fun action(block: suspend () -> Unit) {
        if (busy) return
        busy = true
        message = null
        scope.launch {
            try { block() }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: Exception) { message = failure.message ?: "同步失败，当前输入仍保留" }
            finally { busy = false }
        }
    }

    Scaffold(topBar = {
        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
            Row(Modifier.widthIn(max = 840.dp).fillMaxWidth().padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = { if (selectedId != null) selectedId = null else onBack() }, enabled = !busy) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "返回") }
                Text(
                    selected?.title ?: "我的档案",
                    style = MaterialTheme.typography.titleLarge,
                    modifier = Modifier.weight(1f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                TextButton(onClick = { refresh++ }, enabled = !busy) { Text("刷新") }
            }
        }
    }) { insets ->
        Box(Modifier.fillMaxSize().padding(insets), contentAlignment = Alignment.TopCenter) {
            Column(Modifier.widthIn(max = 840.dp).fillMaxSize().padding(horizontal = 18.dp)) {
            if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            message?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(vertical = 8.dp)) }
            if (selectedId == null || selected == null) {
                Surface(
                    color = MaterialTheme.colorScheme.secondaryContainer,
                    shape = MaterialTheme.shapes.large,
                ) {
                    Text(
                        "按会议、项目或计划整理录音、笔记和待办。档案只保存资料引用，原资料仍保留在各自列表。",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                        modifier = Modifier.fillMaxWidth().padding(16.dp),
                    )
                }
                Button(onClick = { title = ""; description = ""; draftId = UUID.randomUUID().toString(); creating = true }, enabled = !busy, modifier = Modifier.fillMaxWidth()) { Text("新建档案") }
                LazyColumn(verticalArrangement = Arrangement.spacedBy(10.dp), contentPadding = PaddingValues(vertical = 14.dp)) {
                    if (archives.isEmpty()) item {
                        Card(
                            modifier = Modifier.fillMaxWidth(),
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                        ) {
                            Column(Modifier.fillMaxWidth().padding(20.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text("这里还没有档案", style = MaterialTheme.typography.titleMedium)
                                Text("新建档案后，可以把相关资料收在一起查看。", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                    items(archives, key = { it.id }) { archive ->
                        Card(Modifier.fillMaxWidth().clickable(role = Role.Button) { selectedId = archive.id }) {
                            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text(archive.title, style = MaterialTheme.typography.titleMedium)
                                if (archive.description.isNotBlank()) Text(archive.description, style = MaterialTheme.typography.bodySmall, maxLines = 3)
                                Text(
                                    "${archive.references.size} 项资料 · 点按查看",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.primary,
                                )
                            }
                        }
                    }
                }
            } else {
                if (selected.description.isNotBlank()) Text(selected.description, Modifier.padding(vertical = 8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    OutlinedButton(onClick = { editor = selected; title = selected.title; description = selected.description }, enabled = !busy, modifier = Modifier.weight(1f)) { Text("编辑档案") }
                    Button(onClick = { action { resources = api.resources(); resourceQuery = "" } }, enabled = !busy, modifier = Modifier.weight(1f)) { Text("添加资料") }
                }
                TextButton(onClick = { deleteConfirm = true }, enabled = !busy) { Text("删除档案", color = MaterialTheme.colorScheme.error) }
                LazyColumn(verticalArrangement = Arrangement.spacedBy(10.dp), contentPadding = PaddingValues(vertical = 14.dp)) {
                    if (selected.references.isEmpty()) item {
                        Card(
                            modifier = Modifier.fillMaxWidth(),
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                        ) {
                            Column(Modifier.fillMaxWidth().padding(18.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                                Text("档案目前为空", style = MaterialTheme.typography.titleSmall)
                                Text("添加已有录音、笔记或待办的引用即可开始整理。", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                    items(selected.references, key = { it.kind + ":" + it.entityId }) { reference ->
                        Card {
                            Column(Modifier.fillMaxWidth().padding(14.dp)) {
                                Text("${resourceKind(reference.kind)} · ${reference.title ?: "原资料已不可用"}", style = MaterialTheme.typography.titleSmall)
                                Row {
                                    TextButton(onClick = { onOpenResource(reference) }, enabled = reference.available && !busy) { Text("打开原资料") }
                                    TextButton(onClick = { action { accept(api.removeReference(selected, reference)) } }, enabled = !busy) { Text("移出档案") }
                                }
                            }
                        }
                    }
                }
            }
            }
        }
    }

    if (creating || editor != null) AlertDialog(
        onDismissRequest = { if (!busy) { creating = false; editor = null } },
        title = { Text(if (creating) "新建档案" else "编辑档案") },
        text = { Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            OutlinedTextField(title, { title = it.take(120) }, label = { Text("标题") }, singleLine = true, enabled = !busy)
            OutlinedTextField(description, { description = it.take(2000) }, label = { Text("说明（选填）") }, enabled = !busy, minLines = 3)
            message?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
        } },
        confirmButton = { TextButton(onClick = { action {
            val saved = if (creating) api.createArchive(draftId, title.trim(), description.trim()) else api.editArchive(requireNotNull(editor), title.trim(), description.trim())
            accept(saved); selectedId = saved.id; creating = false; editor = null
        } }, enabled = !busy && title.isNotBlank()) { Text("保存") } },
        dismissButton = { TextButton(onClick = { creating = false; editor = null }, enabled = !busy) { Text("取消") } },
    )
    if (deleteConfirm && selected != null) AlertDialog(
        onDismissRequest = { if (!busy) deleteConfirm = false }, title = { Text("删除这个档案？") },
        text = { Text("档案及其中的引用会移除，录音、笔记和待办原资料仍然保留。") },
        confirmButton = { TextButton(onClick = { action { api.deleteArchive(selected); persist(archives.filterNot { it.id == selected.id }); selectedId = null; deleteConfirm = false } }, enabled = !busy) { Text("删除档案") } },
        dismissButton = { TextButton(onClick = { deleteConfirm = false }, enabled = !busy) { Text("取消") } },
    )
    resources?.let { choices -> AlertDialog(
        onDismissRequest = { if (!busy) resources = null }, title = { Text("选择原资料") },
        text = { Column {
            OutlinedTextField(resourceQuery, { resourceQuery = it }, label = { Text("搜索标题") }, singleLine = true)
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(5.dp),
                verticalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                listOf("all" to "全部", "recording" to "录音", "note" to "笔记", "todo" to "待办").forEach { (kind, label) -> FilterChip(selected = kindFilter == kind, onClick = { kindFilter = kind }, label = { Text(label) }) }
            }
            Text("每类显示最近 200 项，添加引用不复制原资料。", style = MaterialTheme.typography.bodySmall)
            LazyColumn(Modifier.heightIn(max = 320.dp)) {
                items(choices.filter { (kindFilter == "all" || it.kind == kindFilter) && (resourceQuery.isBlank() || it.title.orEmpty().contains(resourceQuery, true)) }, key = { it.kind + it.entityId }) { reference ->
                    val exists = selected?.references?.any { it.kind == reference.kind && it.entityId == reference.entityId } == true
                    TextButton(onClick = { val current = selected ?: return@TextButton; action { accept(api.addReference(current, reference)); resources = null } }, enabled = !busy && !exists) { Text("${resourceKind(reference.kind)} · ${reference.title.orEmpty()}${if (exists) "（已添加）" else ""}") }
                }
            }
            message?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
        } },
        confirmButton = { TextButton(onClick = { resources = null }, enabled = !busy) { Text("关闭") } },
    ) }
}

private fun resourceKind(kind: String): String = when (kind) { "recording" -> "录音"; "note" -> "笔记"; "todo" -> "待办"; else -> "资料" }
