package com.meetingnotes.app.ui

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.meetingnotes.app.MeetingApp
import com.meetingnotes.app.data.BriefingItem
import com.meetingnotes.app.data.BriefingSummary
import com.meetingnotes.app.data.DailyBriefing
import com.meetingnotes.app.data.formatBriefingDateLabel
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

    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        LazyColumn(
            modifier = Modifier.widthIn(max = 760.dp).fillMaxSize(),
            contentPadding = PaddingValues(horizontal = 18.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
                    }
                    Column(Modifier.weight(1f)) {
                        Text("每日简报", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold)
                        Text(
                            "AI 汇总每天的重要新闻 · 每天 ${formatTimeLabel(settings.briefingTimeMinutes)} 推送",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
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
                item {
                    Row(
                        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        summaries.forEach { summary ->
                            val selected = summary.date == selectedDate
                            if (selected) {
                                Button(
                                    onClick = { selectDate(summary.date) },
                                    enabled = loadingDate == null,
                                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                                ) { Text(formatBriefingDateLabel(summary.date)) }
                            } else {
                                OutlinedButton(
                                    onClick = { selectDate(summary.date) },
                                    enabled = loadingDate == null,
                                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                                ) { Text(formatBriefingDateLabel(summary.date)) }
                            }
                        }
                    }
                }
            }

            error?.let { message ->
                item {
                    Surface(
                        color = MaterialTheme.colorScheme.errorContainer,
                        shape = MaterialTheme.shapes.medium,
                    ) {
                        Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(message, color = MaterialTheme.colorScheme.onErrorContainer)
                            TextButton(onClick = { scope.launch { refresh(showProgress = briefing == null) } }) {
                                Text("重试")
                            }
                        }
                    }
                }
            }

            val current = briefing
            if (current != null) {
                if (offline) {
                    item {
                        Text(
                            "离线 · 正在显示本机缓存的简报",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                item { BriefingHeaderCard(current) }
                if (current.keyPoints.isNotEmpty()) {
                    item {
                        Card(
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                        ) {
                            Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text("今日要点", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                                current.keyPoints.forEach { point ->
                                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        Text("·", color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Bold)
                                        Text(point, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                                    }
                                }
                            }
                        }
                    }
                }
                current.sections.forEach { section ->
                    item(key = "section-${current.date}-${section.key}") {
                        Text(
                            section.title,
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.padding(top = 6.dp),
                        )
                    }
                    items(
                        items = section.items,
                        key = { "${current.date}-${section.key}-${it.url}-${it.title}" },
                    ) { item -> BriefingItemCard(item) }
                }
                item {
                    Text(
                        "由 AI 根据公开新闻源自动整理，可能存在遗漏或误差，请以原始报道为准。",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 4.dp, bottom = 18.dp),
                    )
                }
            } else if (!loading && error == null) {
                item {
                    Box(Modifier.fillMaxWidth().padding(vertical = 48.dp), contentAlignment = Alignment.Center) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            if (loadingDate != null) CircularProgressIndicator(Modifier.size(28.dp))
                            Text(
                                "暂无简报，通常每天早上更新。",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun BriefingHeaderCard(briefing: DailyBriefing) {
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
        Column(Modifier.fillMaxWidth().padding(18.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                "${formatBriefingDateLabel(briefing.date)} · 每日简报",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.primary,
                fontWeight = FontWeight.SemiBold,
            )
            Text(
                briefing.headline,
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.SemiBold,
            )
            Text(briefing.overview, style = MaterialTheme.typography.bodyMedium)
            Text(
                "共 ${briefing.itemCount} 条 · ${briefing.sourceCount} 类来源",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun BriefingItemCard(item: BriefingItem) {
    val context = LocalContext.current
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(item.title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
            Text(item.summary, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "来源：${item.source}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                )
                if (item.url.startsWith("https://") || item.url.startsWith("http://")) {
                    TextButton(
                        onClick = { openBriefingUrl(context, item.url) },
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                    ) { Text("查看原文") }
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
