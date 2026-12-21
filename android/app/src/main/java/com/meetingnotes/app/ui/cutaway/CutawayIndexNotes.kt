package com.meetingnotes.app.ui.cutaway

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.meetingnotes.app.data.NoteItem
import com.meetingnotes.app.util.formatIsoDate
import com.meetingnotes.app.util.formatSeconds
import com.meetingnotes.app.util.typeLabel

/** A second presentation of the live notes state. Search, cache and requests stay in NotesScreen. */
@Composable
fun CutawayNotesContent(
    notes: List<NoteItem>,
    total: Int,
    loading: Boolean,
    error: String?,
    query: String,
    filter: String,
    onQueryChange: (String) -> Unit,
    onFilterChange: (String) -> Unit,
    onRefresh: () -> Unit,
    onOpenNote: (String) -> Unit,
) {
    val ink = MaterialTheme.colorScheme.onBackground
    val line = ink.copy(alpha = 0.18f)
    LazyColumn(
        modifier = Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background),
        contentPadding = PaddingValues(start = 22.dp, end = 22.dp, top = 18.dp, bottom = 36.dp),
    ) {
        item(key = "cover") {
            CutawayCaption("02 / 归档")
            BoxWithConstraints(
                Modifier.fillMaxWidth().padding(top = 12.dp).clipToBounds(),
            ) {
                val availableWidth = maxWidth
                val largeType = LocalDensity.current.fontScale >= 1.5f
                val titleSize = if (availableWidth < 330.dp || largeType) 48.sp else 58.sp
                Column(Modifier.fillMaxWidth()) {
                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.Top,
                    ) {
                        Column(Modifier.weight(1f).padding(top = 10.dp)) {
                            Text(
                                "笔记",
                                fontWeight = FontWeight.Black,
                                fontSize = titleSize,
                                lineHeight = titleSize * 1.1f,
                                letterSpacing = (-3).sp,
                            )
                            Spacer(Modifier.height(18.dp))
                            CutawayCaption("声音的切片")
                            Row(
                                verticalAlignment = Alignment.Bottom,
                                modifier = Modifier.padding(top = 5.dp),
                            ) {
                                Text(
                                    total.toString().padStart(3, '0'),
                                    fontFamily = FontFamily.Serif,
                                    fontSize = 42.sp,
                                    lineHeight = 48.sp,
                                    fontWeight = FontWeight.Light,
                                )
                                Text(
                                    "份",
                                    Modifier.padding(start = 6.dp, bottom = 5.dp),
                                    style = MaterialTheme.typography.labelSmall,
                                )
                            }
                        }
                        if (!largeType) {
                            CutawayNoteMark(
                                modifier = Modifier
                                    .width(if (availableWidth < 330.dp) 165.dp else 190.dp)
                                    .height(218.dp)
                                    .offset(x = 12.dp, y = (-3).dp),
                            )
                        }
                    }
                    Spacer(Modifier.height(if (largeType) 14.dp else 4.dp))
                    CutawayRule()
                }
            }
        }
        item(key = "search") {
            Row(
                Modifier.fillMaxWidth().heightIn(min = 60.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Icons.Filled.Search, null, Modifier.size(21.dp), tint = ink)
                BasicTextField(
                    value = query,
                    onValueChange = onQueryChange,
                    modifier = Modifier.weight(1f).padding(horizontal = 12.dp, vertical = 14.dp)
                        .semantics { contentDescription = "搜索笔记" },
                    singleLine = true,
                    textStyle = MaterialTheme.typography.bodyLarge.copy(color = ink),
                    cursorBrush = SolidColor(ink),
                    decorationBox = { inner ->
                        Box {
                            if (query.isBlank()) {
                                Text("搜索", style = MaterialTheme.typography.bodyLarge,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            inner()
                        }
                    },
                )
                if (query.isNotEmpty()) {
                    IconButton(onClick = { onQueryChange("") }) {
                        Icon(Icons.Filled.Close, "清空搜索", Modifier.size(20.dp))
                    }
                }
            }
            CutawayRule()
        }
        item(key = "filters") {
            Row(
                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(vertical = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                listOf("" to "全部", "meeting" to "会议", "course" to "课程", "auto" to "未分类").forEach { (value, label) ->
                    IndexTextTab(label, filter == value, { onFilterChange(value) })
                }
            }
        }
        item(key = "status") {
            Row(
                Modifier.fillMaxWidth().padding(top = 10.dp, bottom = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                CutawayCaption(
                    when {
                        loading && notes.isNotEmpty() -> "更新中 · 暂显旧结果"
                        query.isNotBlank() || filter.isNotBlank() -> "筛选结果 / $total"
                        else -> "最近归档"
                    },
                    Modifier.weight(1f),
                )
                if (loading) CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 1.5.dp, color = ink)
                IconButton(onClick = onRefresh, enabled = !loading) {
                    Icon(Icons.Filled.Refresh, "刷新笔记", Modifier.size(20.dp))
                }
            }
            CutawayRule()
        }
        if (error != null) {
            item(key = "error") {
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(vertical = 3.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(Modifier.width(2.dp).height(27.dp).background(MaterialTheme.colorScheme.error))
                    Text(
                        if (notes.isEmpty()) "离线 · 暂无缓存" else "离线 · 已保留本机结果",
                        Modifier.weight(1f).padding(start = 10.dp),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    TextButton(onClick = onRefresh) { Text("重试") }
                }
            }
        }
        if (loading && notes.isEmpty()) {
            item(key = "loading") {
                Row(
                    Modifier.fillMaxWidth().padding(vertical = 42.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 1.5.dp, color = ink)
                    CutawayCaption("读取中")
                }
            }
        }
        if (!loading && error == null && notes.isEmpty()) {
            item(key = "empty") {
                Column(Modifier.fillMaxWidth().padding(top = 30.dp, bottom = 38.dp)) {
                    Text("—", fontSize = 48.sp, fontFamily = FontFamily.Serif, color = ink)
                    Text(if (query.isNotBlank() || filter.isNotBlank()) "未检出记录" else "尚未封存",
                        style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                    Text(if (query.isNotBlank() || filter.isNotBlank()) "调整搜索或筛选" else "录音同步后，笔记会出现在这里",
                        modifier = Modifier.padding(top = 8.dp), style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
        itemsIndexed(notes, key = { _, note -> note.jobId }) { index, note ->
            CutawayNoteIndexRow(note, index + 1, line, onClick = { onOpenNote(note.jobId) })
        }
    }
}

@Composable
internal fun IndexTextTab(label: String, selected: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val ink = MaterialTheme.colorScheme.onBackground
    val paper = MaterialTheme.colorScheme.background
    Box(
        modifier = modifier
            .background(if (selected) ink else androidx.compose.ui.graphics.Color.Transparent)
            .selectable(selected = selected, role = Role.Tab, onClick = onClick)
            .heightIn(min = 48.dp)
            .padding(horizontal = 16.dp, vertical = 13.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, color = if (selected) paper else ink, style = MaterialTheme.typography.labelLarge,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal)
    }
}

@Composable
private fun CutawayNoteIndexRow(
    note: NoteItem,
    number: Int,
    line: androidx.compose.ui.graphics.Color,
    onClick: () -> Unit,
) {
    val ink = MaterialTheme.colorScheme.onBackground
    Row(
        Modifier.fillMaxWidth().clickable(role = Role.Button, onClick = onClick)
            .drawBehind {
                drawLine(line, Offset(33.dp.toPx(), 0f), Offset(33.dp.toPx(), size.height), 1.dp.toPx())
                drawLine(line, Offset(0f, size.height), Offset(size.width, size.height), 1.dp.toPx())
            }
            .padding(vertical = 18.dp),
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        CutawayCaption(number.toString().padStart(2, '0'), Modifier.width(27.dp).padding(top = 3.dp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(9.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                CutawayCaption(typeLabel(note.contentType), color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (note.summaryStatus != "ready") {
                    Text(if (note.summaryStatus == "pending") " · 待整理" else " · 仅转写",
                        style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Spacer(Modifier.weight(1f))
                if (note.pinned) Icon(Icons.Filled.PushPin, "已固定", Modifier.size(14.dp), tint = ink)
            }
            Text(
                note.topic.ifBlank { note.title.ifBlank { "未命名记录" } },
                fontSize = 23.sp,
                lineHeight = 31.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            if (note.summary.isNotBlank()) {
                Text(note.summary, style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1,
                    overflow = TextOverflow.Ellipsis)
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                val duration = formatSeconds(note.durationS)
                Text(
                    buildList {
                        add(formatIsoDate(note.createdAt))
                        if (duration.isNotBlank()) add(duration)
                        if (note.files.isNotEmpty()) add("${note.files.size} 附件")
                    }.joinToString(" · "),
                    Modifier.weight(1f),
                    style = MaterialTheme.typography.labelSmall,
                    fontFamily = FontFamily.Monospace,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Icon(Icons.AutoMirrored.Filled.ArrowForward, null, Modifier.padding(start = 8.dp).size(18.dp), tint = ink)
            }
        }
    }
}
