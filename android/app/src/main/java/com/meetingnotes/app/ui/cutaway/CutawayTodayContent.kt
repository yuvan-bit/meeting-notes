package com.meetingnotes.app.ui.cutaway

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.meetingnotes.app.data.formatBriefingDateLabel
import com.meetingnotes.app.ui.TodaySnapshot
import com.meetingnotes.app.ui.rememberAvatarImage

/** The alternate "cutaway" cover: an editorial front page with the quote as a dark plate. */
@Composable
internal fun CutawayTodayContent(
    snapshot: TodaySnapshot,
    onOpenBriefing: () -> Unit,
    onOpenProfile: () -> Unit,
    onOpenTodo: (String) -> Unit,
    onOpenTodos: () -> Unit,
    onCreateTodo: () -> Unit,
    onOpenRecord: () -> Unit,
    onOpenSemester: () -> Unit,
) {
    val ink = MaterialTheme.colorScheme.onBackground
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val surface = MaterialTheme.colorScheme.surface
    val paper = CutawayPalette.Paper
    val largeType = LocalDensity.current.fontScale >= 1.5f
    var quoteExpanded by rememberSaveable(snapshot.day) { mutableStateOf(false) }
    val reading = snapshot.reading
    val briefing = snapshot.briefing
    LazyColumn(
        modifier = Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background),
        contentPadding = PaddingValues(start = 22.dp, end = 22.dp, top = 12.dp, bottom = 36.dp),
    ) {
        item(key = "masthead") {
            Row(
                modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                CutawayCaption("01 / 今日", Modifier.weight(1f))
                Box(
                    modifier = Modifier
                        .size(48.dp)
                        .clickable(role = Role.Button, onClick = onOpenProfile)
                        .semantics { contentDescription = "我的账号与设置" },
                    contentAlignment = Alignment.Center,
                ) {
                    val avatarImage = rememberAvatarImage(snapshot.avatar)
                    Box(
                        Modifier.size(36.dp).background(ink),
                        contentAlignment = Alignment.Center,
                    ) {
                        if (avatarImage != null) {
                            Image(
                                bitmap = avatarImage,
                                contentDescription = null,
                                modifier = Modifier.fillMaxSize(),
                                contentScale = ContentScale.Crop,
                            )
                        } else {
                            Text(
                                snapshot.initial,
                                color = MaterialTheme.colorScheme.background,
                                fontFamily = FontFamily.Serif,
                                fontWeight = FontWeight.Bold,
                                fontSize = 18.sp,
                            )
                        }
                    }
                }
            }
            CutawayRule()
        }

        item(key = "title") {
            Column(Modifier.fillMaxWidth().padding(top = 14.dp)) {
                Text(
                    "今日",
                    color = ink,
                    fontFamily = FontFamily.SansSerif,
                    fontWeight = FontWeight.Black,
                    fontSize = if (largeType) 46.sp else 62.sp,
                    lineHeight = if (largeType) 54.sp else 68.sp,
                    letterSpacing = (-2.5).sp,
                )
                Row(
                    Modifier.fillMaxWidth().padding(top = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    CutawayCaption("${snapshot.dateLabel} / ${snapshot.weekday}", Modifier.weight(1f), color = muted)
                    CutawayCaption("DAY ${snapshot.day.dayOfYear.toString().padStart(3, '0')}", color = muted)
                }
                Spacer(Modifier.height(12.dp))
                CutawaySpectrum()
            }
        }

        item(key = "quote") {
            Column(
                Modifier.fillMaxWidth().padding(top = 20.dp)
                    .clickable(role = Role.Button) { quoteExpanded = !quoteExpanded }
                    .semantics {
                        contentDescription = "每日一读：${reading.text}，${reading.author}"
                        stateDescription = if (quoteExpanded) "已展开释义" else "已收起，轻触展开释义"
                    }
                    .background(CutawayPalette.Dark)
                    .padding(horizontal = 18.dp, vertical = 16.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    CutawayCaption(
                        "每日一读 / READING",
                        Modifier.weight(1f),
                        color = CutawayPalette.Spectrum[2],
                    )
                    Text(
                        if (quoteExpanded) "收起" else "释义",
                        style = MaterialTheme.typography.labelSmall,
                        color = paper.copy(alpha = 0.82f),
                    )
                    Icon(
                        if (quoteExpanded) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                        tint = paper,
                    )
                }
                Spacer(Modifier.height(10.dp))
                Text(
                    "“",
                    color = CutawayPalette.Spectrum[2],
                    fontFamily = FontFamily.Serif,
                    fontWeight = FontWeight.Bold,
                    fontSize = 44.sp,
                    lineHeight = 28.sp,
                )
                Text(
                    reading.text,
                    color = paper,
                    fontFamily = FontFamily.Serif,
                    fontWeight = FontWeight.Medium,
                    fontSize = if (largeType) 20.sp else 23.sp,
                    lineHeight = if (largeType) 31.sp else 35.sp,
                )
                Row(
                    Modifier.padding(top = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(Modifier.width(20.dp).height(1.dp).background(paper.copy(alpha = 0.55f)))
                    Spacer(Modifier.width(8.dp))
                    CutawayCaption(
                        "${reading.author} · ${reading.source}",
                        color = paper.copy(alpha = 0.82f),
                    )
                }
                AnimatedVisibility(visible = quoteExpanded) {
                    Column(Modifier.padding(top = 14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        HorizontalDivider(color = paper.copy(alpha = 0.24f))
                        CutawayCaption("释义 / NOTE", color = paper.copy(alpha = 0.82f))
                        Text(
                            reading.meaning,
                            color = paper.copy(alpha = 0.92f),
                            fontFamily = FontFamily.Serif,
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    }
                }
            }
            CutawaySpectrum()
        }

        item(key = "briefing") {
            Column(Modifier.fillMaxWidth().padding(top = 24.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    CutawayCaption("每日简报 / BRIEFING", Modifier.weight(1f), color = muted)
                    CutawayCaption("头版", color = muted)
                }
                Spacer(Modifier.height(9.dp))
                Column(
                    Modifier.fillMaxWidth()
                        .border(1.dp, ink.copy(alpha = 0.72f), RectangleShape)
                        .clickable(role = Role.Button, onClick = onOpenBriefing)
                        .background(surface)
                        .padding(horizontal = 18.dp, vertical = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text(
                        briefing?.headline?.ifBlank { null } ?: "今日简报",
                        color = ink,
                        fontFamily = FontFamily.Serif,
                        fontWeight = FontWeight.Bold,
                        fontSize = if (largeType) 23.sp else 27.sp,
                        lineHeight = if (largeType) 32.sp else 37.sp,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        briefing?.overview?.ifBlank { null }
                            ?: "今日简报尚未生成，点开可查看往期要闻与原文，或稍后再来刷新。",
                        style = MaterialTheme.typography.bodyMedium,
                        color = muted,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Row(
                        Modifier.fillMaxWidth().padding(top = 2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        CutawayCaption(
                            briefing?.let {
                                "${formatBriefingDateLabel(it.date)} · ${it.itemCount} 条 · ${it.sourceCount} 源"
                            } ?: "通常每天早上更新",
                            Modifier.weight(1f),
                            color = muted,
                        )
                        Text(
                            if (briefing == null) "往期" else "阅读",
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.Bold,
                            color = ink,
                        )
                        Icon(
                            Icons.AutoMirrored.Filled.ArrowForward,
                            contentDescription = null,
                            modifier = Modifier.padding(start = 4.dp).size(18.dp),
                            tint = ink,
                        )
                    }
                }
            }
        }

        item(key = "agenda-head") {
            Row(
                Modifier.fillMaxWidth().padding(top = 24.dp, bottom = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                CutawayCaption("今日安排 / AGENDA", Modifier.weight(1f), color = muted)
                CutawayCaption(if (snapshot.nextTodo == null) "00" else "01", color = muted)
            }
            CutawayRule()
        }

        item(key = "agenda") {
            val next = snapshot.nextTodo
            if (next != null) {
                Row(
                    Modifier.fillMaxWidth()
                        .clickable(role = Role.Button) { onOpenTodo(next.id) }
                        .heightIn(min = 76.dp).padding(vertical = 14.dp),
                    verticalAlignment = Alignment.Top,
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    CutawayCaption("01", Modifier.width(26.dp).padding(top = 5.dp), color = muted)
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            next.title,
                            color = ink,
                            fontFamily = FontFamily.Serif,
                            fontWeight = FontWeight.Bold,
                            fontSize = if (largeType) 19.sp else 21.sp,
                            lineHeight = if (largeType) 28.sp else 30.sp,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        val due = next.dueText.ifBlank { next.dueDate.orEmpty() }
                        CutawayCaption(if (due.isBlank()) "下一件事" else "下一件事 · $due", color = muted)
                    }
                    Icon(
                        Icons.AutoMirrored.Filled.ArrowForward,
                        contentDescription = null,
                        modifier = Modifier.padding(top = 5.dp).size(19.dp),
                        tint = ink,
                    )
                }
            } else {
                Row(
                    Modifier.fillMaxWidth()
                        .clickable(role = Role.Button, onClick = onCreateTodo)
                        .heightIn(min = 72.dp).padding(vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    CutawayCaption("01", Modifier.width(26.dp), color = muted)
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(
                            "今天没有排队的待办",
                            color = ink,
                            fontFamily = FontFamily.Serif,
                            fontWeight = FontWeight.Bold,
                            fontSize = 19.sp,
                        )
                        CutawayCaption("留白的一天 · 点此新建一项", color = muted)
                    }
                    TextButton(onClick = onCreateTodo) { Text("新建", color = ink) }
                }
            }
            CutawayRule()
        }

        item(key = "links") {
            Column(Modifier.fillMaxWidth()) {
                if (snapshot.mainPhone) {
                    CutawayIndexLink("02", "开始录音", onOpenRecord, detail = "采集一段新的声音")
                }
                CutawayIndexLink("03", "本周课表", onOpenSemester, detail = "查看周次、课程与教室")
                CutawayIndexLink("04", "账号与设置", onOpenProfile, detail = "资料、档案与界面样式")
                CutawayIndexLink("05", "全部待办", onOpenTodos, detail = "按时间查看所有事项")
            }
        }

        item(key = "motto") {
            Text(
                "记录，让日常有序。",
                Modifier.fillMaxWidth().padding(top = 22.dp),
                color = muted,
                fontFamily = FontFamily.Serif,
                style = MaterialTheme.typography.bodySmall,
                letterSpacing = 1.sp,
            )
            CutawayCaption("LINGXU DAILY", Modifier.padding(top = 6.dp), color = muted)
        }
    }
}
