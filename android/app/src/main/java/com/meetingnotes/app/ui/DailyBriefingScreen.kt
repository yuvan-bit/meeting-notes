package com.meetingnotes.app.ui

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.meetingnotes.app.MeetingApp
import com.meetingnotes.app.data.BriefingItem
import com.meetingnotes.app.data.BriefingSummary
import com.meetingnotes.app.data.DailyBriefing
import com.meetingnotes.app.data.formatBriefingDateLabel
import com.meetingnotes.app.ui.theme.AdaptiveShape
import com.meetingnotes.app.ui.theme.LocalCutawayUi
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
fun DailyBriefingScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val container = (context.applicationContext as MeetingApp).container
    val settings = container.settings
    val scope = rememberCoroutineScope()
    var briefing by remember { mutableStateOf(container.dailyBriefingStore.load()) }
    var summaries by remember { mutableStateOf<List<BriefingSummary>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    var loadingDate by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var offline by remember { mutableStateOf(false) }
    var selectedDate by remember { mutableStateOf(briefing?.date.orEmpty()) }

    suspend fun refresh(showProgress: Boolean) {
        if (showProgress) loading = true
        error = null
        val latest = runCatching { container.api.latestBriefing() }
        latest.fold(
            onSuccess = { remote ->
                if (remote != null) {
                    briefing = remote
                    selectedDate = remote.date
                    offline = false
                    runCatching { container.dailyBriefingStore.save(settings.localDataOwnerScope, remote) }
                } else if (briefing == null) {
                    error = "今日简报尚未生成，通常每天早上更新。"
                }
                summaries = runCatching { container.api.listBriefings(14) }.getOrDefault(summaries)
            },
            onFailure = { failure ->
                if (failure is CancellationException) throw failure
                if (briefing == null) {
                    error = if (!settings.isPaired) "请先登录账号" else "暂时无法获取简报，请检查网络后重试。"
                } else {
                    offline = true
                }
            },
        )
        loading = false
    }

    LaunchedEffect(Unit) { refresh(showProgress = true) }

    fun selectDate(date: String) {
        if (date == selectedDate && briefing?.date == date) return
        if (date == briefing?.date) {
            selectedDate = date
            return
        }
        scope.launch {
            loadingDate = date
            try {
                val detail = container.api.briefingByDate(date)
                if (detail != null) {
                    briefing = detail
                    selectedDate = date
                    offline = false
                    error = null
                } else {
                    error = "该日期暂无简报。"
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                error = "该日简报暂时无法读取，请检查网络后重试。"
            } finally {
                loadingDate = null
            }
        }
    }

    val colors = MaterialTheme.colorScheme
    val cutaway = LocalCutawayUi.current
    Box(Modifier.fillMaxSize().background(colors.background), contentAlignment = Alignment.TopCenter) {
        LazyColumn(
            modifier = Modifier.widthIn(max = 760.dp).fillMaxSize(),
            contentPadding = PaddingValues(start = 18.dp, end = 18.dp, top = 10.dp, bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item(key = "header") {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
                    }
                    Column(Modifier.weight(1f)) {
                        if (cutaway) {
                            Text(
                                "DAILY BRIEFING",
                                style = MaterialTheme.typography.labelSmall,
                                fontFamily = FontFamily.Monospace,
                                letterSpacing = 0.8.sp,
                                color = colors.onSurfaceVariant,
                            )
                        }
                        Text(
                            "每日简报",
                            style = MaterialTheme.typography.headlineSmall,
                            fontWeight = FontWeight.Bold,
                        )
                        Text(
                            "AI 汇总每天的重要新闻 · 每天 ${formatTimeLabel(settings.briefingTimeMinutes)} 推送",
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.onSurfaceVariant,
                        )
                    }
                    IconButton(
                        onClick = { scope.launch { refresh(showProgress = briefing == null) } },
                        enabled = !loading && loadingDate == null,
                    ) {
                        Icon(Icons.Filled.Refresh, contentDescription = "刷新简报")
                    }
                }
                if (loading || loadingDate != null) {
                    Spacer(Modifier.height(6.dp))
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                }
            }

            if (summaries.size > 1) {
                item(key = "dates") {
                    Row(
                        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        summaries.forEach { summary ->
                            val selected = summary.date == selectedDate
                            Surface(
                                shape = AdaptiveShape(RoundedCornerShape(50)),
                                color = if (selected) colors.primary else colors.surface,
                                contentColor = if (selected) colors.onPrimary else colors.onSurface,
                                border = if (selected) null else BorderStroke(1.dp, colors.outlineVariant),
                                modifier = Modifier.heightIn(min = 44.dp).selectable(
                                    selected = selected,
                                    enabled = loadingDate == null,
                                    role = Role.Tab,
                                    onClick = { selectDate(summary.date) },
                                ),
                            ) {
                                Box(
                                    Modifier.padding(horizontal = 15.dp, vertical = 10.dp),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Text(
                                        formatBriefingDateLabel(summary.date),
                                        style = MaterialTheme.typography.labelLarge,
                                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
                                    )
                                }
                            }
                        }
                    }
                }
            }

            error?.let { message ->
                item(key = "error") {
                    Surface(
                        color = colors.errorContainer,
                        shape = AdaptiveShape(RoundedCornerShape(18.dp)),
                    ) {
                        Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(message, color = colors.onErrorContainer, style = MaterialTheme.typography.bodyMedium)
                            TextButton(onClick = { scope.launch { refresh(showProgress = briefing == null) } }) {
                                Text("重试", color = colors.onErrorContainer)
                            }
                        }
                    }
                }
            }

            val current = briefing
            if (current != null) {
                if (offline) {
                    item(key = "offline") {
                        Row(Modifier.fillMaxWidth().heightIn(min = 32.dp), verticalAlignment = Alignment.CenterVertically) {
                            Box(Modifier.width(3.dp).height(16.dp).background(colors.error))
                            Text(
                                "离线 · 正在显示本机缓存的简报",
                                Modifier.padding(start = 9.dp),
                                style = MaterialTheme.typography.labelMedium,
                                color = colors.onSurfaceVariant,
                            )
                        }
                    }
                }
                item(key = "hero-${current.date}") { BriefingHeroCard(current) }
                if (current.keyPoints.isNotEmpty()) {
                    item(key = "points-${current.date}") { BriefingKeyPoints(current.keyPoints) }
                }
                current.sections.forEachIndexed { index, section ->
                    item(key = "section-${current.date}-${section.key}") {
                        Row(
                            Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 2.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Box(Modifier.width(3.dp).height(18.dp).background(colors.primary))
                            Spacer(Modifier.width(9.dp))
                            Text(
                                section.title,
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.weight(1f),
                            )
                            Text(
                                "${(index + 1).toString().padStart(2, '0')} / ${current.sections.size.toString().padStart(2, '0')}",
                                style = MaterialTheme.typography.labelSmall,
                                fontFamily = FontFamily.Monospace,
                                color = colors.onSurfaceVariant,
                            )
                        }
                    }
                    items(
                        items = section.items,
                        key = { "${current.date}-${section.key}-${it.url}-${it.title}" },
                    ) { item -> BriefingItemCard(item) }
                }
                item(key = "disclaimer") {
                    Text(
                        "由 AI 根据公开新闻源自动整理，可能存在遗漏或误差，请以原始报道为准。",
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.onSurfaceVariant,
                        modifier = Modifier.padding(top = 6.dp),
                    )
                }
            } else if (loading) {
                item(key = "loading") {
                    Column(
                        Modifier.fillMaxWidth().padding(vertical = 56.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        CircularProgressIndicator(Modifier.size(28.dp), strokeWidth = 2.dp)
                        Text("正在整理今日要闻…", style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
                    }
                }
            } else if (error == null) {
                item(key = "empty") {
                    Column(
                        Modifier.fillMaxWidth().padding(vertical = 56.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            "暂无简报",
                            style = MaterialTheme.typography.titleLarge,
                            color = colors.onSurface,
                        )
                        Text(
                            "通常每天早上更新，稍后再来看看。",
                            style = MaterialTheme.typography.bodyMedium,
                            color = colors.onSurfaceVariant,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun BriefingHeroCard(briefing: DailyBriefing) {
    val colors = MaterialTheme.colorScheme
    val accent = Color(0xFFD9BC82)
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = AdaptiveShape(RoundedCornerShape(28.dp)),
        colors = CardDefaults.cardColors(containerColor = colors.primary, contentColor = colors.onPrimary),
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
    ) {
        Box(Modifier.fillMaxWidth()) {
            Canvas(Modifier.matchParentSize()) {
                repeat(3) { index ->
                    drawCircle(
                        color = colors.onPrimary.copy(alpha = 0.16f - index * 0.04f),
                        radius = (70 + index * 34).dp.toPx(),
                        center = Offset(size.width - 14.dp.toPx(), 8.dp.toPx()),
                        style = Stroke(1.dp.toPx()),
                    )
                }
            }
            Column(
                Modifier.fillMaxWidth().padding(horizontal = 22.dp, vertical = 22.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.width(18.dp).height(1.dp).background(accent))
                    Spacer(Modifier.width(8.dp))
                    Text(
                        "DAILY BRIEFING · ${formatBriefingDateLabel(briefing.date)}",
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.SemiBold,
                        letterSpacing = 1.3.sp,
                        color = accent,
                    )
                }
                Text(
                    briefing.headline,
                    style = MaterialTheme.typography.headlineMedium,
                    fontWeight = FontWeight.Bold,
                    lineHeight = 36.sp,
                    color = colors.onPrimary,
                )
                Text(
                    briefing.overview,
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.onPrimary.copy(alpha = 0.88f),
                )
                Row(
                    Modifier.fillMaxWidth().padding(top = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        "共 ${briefing.itemCount} 条 · ${briefing.sourceCount} 类来源",
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.onPrimary.copy(alpha = 0.74f),
                        modifier = Modifier.weight(1f),
                    )
                    Icon(
                        Icons.AutoMirrored.Filled.ArrowForward,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                        tint = colors.onPrimary.copy(alpha = 0.7f),
                    )
                    Spacer(Modifier.width(4.dp))
                    Text(
                        "向下阅读要点",
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.onPrimary.copy(alpha = 0.74f),
                    )
                }
            }
        }
    }
}

@Composable
private fun BriefingKeyPoints(points: List<String>) {
    val colors = MaterialTheme.colorScheme
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = AdaptiveShape(RoundedCornerShape(22.dp)),
        color = colors.surface,
        border = BorderStroke(1.dp, colors.outlineVariant),
    ) {
        Column(
            Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("今日要点", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                Spacer(Modifier.weight(1f))
                Text(
                    "KEY POINTS",
                    style = MaterialTheme.typography.labelSmall,
                    fontFamily = FontFamily.Monospace,
                    letterSpacing = 0.8.sp,
                    color = colors.onSurfaceVariant,
                )
            }
            points.forEachIndexed { index, point ->
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        (index + 1).toString().padStart(2, '0'),
                        style = MaterialTheme.typography.labelMedium,
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Bold,
                        color = colors.primary,
                        modifier = Modifier.padding(top = 2.dp),
                    )
                    Text(point, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                }
            }
        }
    }
}

@Composable
private fun BriefingItemCard(item: BriefingItem) {
    val context = LocalContext.current
    val colors = MaterialTheme.colorScheme
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = AdaptiveShape(RoundedCornerShape(20.dp)),
        color = colors.surface,
        border = BorderStroke(1.dp, colors.outlineVariant),
    ) {
        Column(
            Modifier.fillMaxWidth().padding(start = 16.dp, end = 12.dp, top = 14.dp, bottom = 8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(
                item.title,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                color = colors.onSurface,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                item.summary,
                style = MaterialTheme.typography.bodyMedium,
                color = colors.onSurfaceVariant,
                maxLines = 4,
                overflow = TextOverflow.Ellipsis,
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "来源 · ${item.source.ifBlank { "公开新闻" }}",
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (item.url.startsWith("https://") || item.url.startsWith("http://")) {
                    TextButton(
                        onClick = { openBriefingUrl(context, item.url) },
                        modifier = Modifier.heightIn(min = 44.dp),
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                    ) { Text("查看原文 ↗", style = MaterialTheme.typography.labelLarge) }
                }
            }
        }
    }
}

private fun formatTimeLabel(minutesOfDay: Int): String =
    com.meetingnotes.app.data.formatBriefingTimeLabel(minutesOfDay)

private fun openBriefingUrl(context: Context, url: String) {
    val parsed = runCatching { Uri.parse(url) }.getOrNull() ?: return
    val scheme = parsed.scheme?.lowercase()
    if (scheme != "http" && scheme != "https") return
    val intent = Intent(Intent.ACTION_VIEW, parsed).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    runCatching { context.startActivity(intent) }
        .onFailure { Toast.makeText(context, "没有可用的浏览器打开原文", Toast.LENGTH_SHORT).show() }
}
