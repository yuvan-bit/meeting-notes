package com.meetingnotes.app.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.CalendarMonth
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.meetingnotes.app.MeetingApp
import com.meetingnotes.app.data.AccountAvatarCache
import com.meetingnotes.app.data.AccountProfileTransport
import com.meetingnotes.app.data.DailyBriefing
import com.meetingnotes.app.data.TodoItem
import com.meetingnotes.app.data.formatBriefingDateLabel
import com.meetingnotes.app.personal.DailyReading
import com.meetingnotes.app.personal.DailyReadings
import com.meetingnotes.app.personal.ReminderPlan
import com.meetingnotes.app.ui.cutaway.CutawayTodayContent
import com.meetingnotes.app.ui.theme.LocalCutawayUi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.util.Locale

/** Everything the Today cover needs, gathered once so both visual styles stay in sync. */
internal data class TodaySnapshot(
    val day: LocalDate,
    val reading: DailyReading,
    val briefing: DailyBriefing?,
    val nextTodo: TodoItem?,
    val nickname: String,
    val mainPhone: Boolean,
    val avatar: ByteArray? = null,
) {
    val dateLabel: String get() = day.format(DateTimeFormatter.ofPattern("M月d日", Locale.CHINA))
    val weekday: String get() = day.dayOfWeek.getDisplayName(TextStyle.FULL, Locale.CHINA)
    val initial: String get() = nickname.trim().take(1).ifBlank { "聆" }
}

@Composable
fun TodayScreen(
    onOpenBriefing: () -> Unit,
    onOpenProfile: () -> Unit,
    onOpenTodo: (String) -> Unit,
    onOpenTodos: () -> Unit,
    onCreateTodo: () -> Unit,
    onOpenRecord: () -> Unit,
    onOpenSemester: () -> Unit,
) {
    val context = LocalContext.current
    val container = (context.applicationContext as MeetingApp).container
    val settings = container.settings
    val owner = settings.localDataOwnerScope
    var now by remember { mutableStateOf(LocalDateTime.now()) }
    LaunchedEffect(Unit) {
        while (isActive) {
            now = LocalDateTime.now()
            delay(30_000L)
        }
    }
    var briefing by remember(owner) { mutableStateOf(container.dailyBriefingStore.load()) }
    val todoState by container.todoStore.state.collectAsState()
    val mainPhone = settings.deviceKind != "capture"
    val nextTodo = remember(todoState.items, mainPhone) {
        if (mainPhone) ReminderPlan.next(todoState.items) else null
    }
    val profileRevision by settings.accountProfileRevision.collectAsState()
    val profile = remember(owner, profileRevision) { settings.cachedAccountProfile() }
    var avatar by remember(owner) { mutableStateOf<ByteArray?>(null) }
    LaunchedEffect(owner, profile?.avatarAssetId) {
        val assetId = profile?.avatarAssetId
        avatar = null
        if (owner.isNotBlank() && AccountAvatarCache.isValidAssetId(assetId)) {
            val id = assetId.orEmpty()
            val cacheDir = context.cacheDir
            val cached = withContext(Dispatchers.IO) { AccountAvatarCache.readCached(cacheDir, owner, id) }
            avatar = cached
            if (cached == null && settings.token.isNotBlank() && settings.serverUrl.isNotBlank()) {
                val fetched = runCatching { AccountProfileTransport(settings).image(id) }.getOrNull()
                if (fetched != null) {
                    avatar = fetched
                    withContext(Dispatchers.IO) {
                        AccountAvatarCache.writeCached(cacheDir, owner, id, fetched)
                    }
                }
            }
        }
    }
    LaunchedEffect(owner) {
        if (owner.isBlank() || !settings.isPaired) return@LaunchedEffect
        val remote = runCatching { container.api.latestBriefing() }.getOrNull() ?: return@LaunchedEffect
        briefing = remote
        runCatching { container.dailyBriefingStore.save(owner, remote) }
    }
    val day = now.toLocalDate()
    val snapshot = TodaySnapshot(
        day = day,
        reading = DailyReadings.forDate(day),
        briefing = briefing,
        nextTodo = nextTodo,
        nickname = profile?.nickname?.ifBlank { null } ?: "聆",
        mainPhone = mainPhone,
        avatar = avatar,
    )
    if (LocalCutawayUi.current) {
        CutawayTodayContent(
            snapshot = snapshot,
            onOpenBriefing = onOpenBriefing,
            onOpenProfile = onOpenProfile,
            onOpenTodo = onOpenTodo,
            onOpenTodos = onOpenTodos,
            onCreateTodo = onCreateTodo,
            onOpenRecord = onOpenRecord,
            onOpenSemester = onOpenSemester,
        )
    } else {
        PaperTodayContent(
            snapshot = snapshot,
            onOpenBriefing = onOpenBriefing,
            onOpenProfile = onOpenProfile,
            onOpenTodo = onOpenTodo,
            onOpenTodos = onOpenTodos,
            onCreateTodo = onCreateTodo,
            onOpenRecord = onOpenRecord,
            onOpenSemester = onOpenSemester,
        )
    }
}

/** The default "paper & ink" cover: a quiet morning broadsheet with two lead columns. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PaperTodayContent(
    snapshot: TodaySnapshot,
    onOpenBriefing: () -> Unit,
    onOpenProfile: () -> Unit,
    onOpenTodo: (String) -> Unit,
    onOpenTodos: () -> Unit,
    onCreateTodo: () -> Unit,
    onOpenRecord: () -> Unit,
    onOpenSemester: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val gold = Color(0xFFD9BC82)
    var quoteExpanded by rememberSaveable(snapshot.day) { mutableStateOf(false) }
    LazyColumn(
        modifier = Modifier.fillMaxSize().background(colors.background),
        contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 14.dp, bottom = 34.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        item(key = "masthead") {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                BrandMark(Modifier.size(32.dp))
                Spacer(Modifier.width(9.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        "聆序",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 3.sp,
                        color = colors.onBackground,
                    )
                    Text(
                        "LINGXU · DAILY",
                        style = MaterialTheme.typography.labelSmall,
                        fontSize = 9.sp,
                        letterSpacing = 1.7.sp,
                        color = colors.secondary,
                    )
                }
                Box(
                    modifier = Modifier
                        .size(48.dp)
                        .clip(CircleShape)
                        .background(colors.surface)
                        .border(1.dp, colors.outlineVariant, CircleShape)
                        .clickable(role = Role.Button, onClick = onOpenProfile)
                        .semantics { contentDescription = "我的账号与设置" },
                    contentAlignment = Alignment.Center,
                ) {
                    val avatarImage = rememberAvatarImage(snapshot.avatar)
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
                            fontFamily = FontFamily.Serif,
                            fontWeight = FontWeight.Bold,
                            fontSize = 19.sp,
                            color = colors.primary,
                        )
                    }
                }
            }
        }

        item(key = "title") {
            Column(Modifier.fillMaxWidth().padding(top = 2.dp)) {
                Text(
                    "今日",
                    fontFamily = FontFamily.Serif,
                    fontWeight = FontWeight.Medium,
                    fontSize = 46.sp,
                    lineHeight = 52.sp,
                    letterSpacing = 2.sp,
                    color = colors.onBackground,
                )
                Row(Modifier.padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.width(28.dp).height(1.dp).background(gold))
                    Spacer(Modifier.width(10.dp))
                    Text(
                        "${snapshot.dateLabel} · ${snapshot.weekday}",
                        style = MaterialTheme.typography.labelMedium,
                        letterSpacing = 1.sp,
                        color = colors.onSurfaceVariant,
                    )
                }
            }
        }

        item(key = "briefing") {
            BriefingHeroCard(snapshot, onOpenBriefing, gold)
        }

        item(key = "quote") {
            DailyQuoteCard(
                snapshot = snapshot,
                expanded = quoteExpanded,
                onToggle = { quoteExpanded = !quoteExpanded },
            )
        }

        item(key = "agenda-head") {
            Row(
                modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("今日安排", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                Spacer(Modifier.width(10.dp))
                Box(Modifier.weight(1f).height(1.dp).background(colors.outlineVariant))
                Spacer(Modifier.width(4.dp))
                TextButton(
                    onClick = onOpenTodos,
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                    modifier = Modifier.heightIn(min = 48.dp),
                ) { Text("全部待办 →", style = MaterialTheme.typography.labelLarge, color = colors.primary) }
            }
        }

        item(key = "agenda") {
            NextActionPanel(snapshot.nextTodo, onOpenTodo, onCreateTodo)
        }

        item(key = "actions") {
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (snapshot.mainPhone) {
                    Button(
                        onClick = onOpenRecord,
                        modifier = Modifier.heightIn(min = 50.dp),
                        shape = RoundedCornerShape(16.dp),
                        contentPadding = PaddingValues(horizontal = 20.dp, vertical = 12.dp),
                    ) {
                        Icon(Icons.Filled.Mic, contentDescription = null, modifier = Modifier.size(20.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("开始录音")
                    }
                }
                OutlinedButton(
                    onClick = onOpenSemester,
                    modifier = Modifier.heightIn(min = 50.dp),
                    shape = RoundedCornerShape(16.dp),
                    contentPadding = PaddingValues(horizontal = 18.dp, vertical = 12.dp),
                    border = BorderStroke(1.dp, colors.outlineVariant),
                ) {
                    Icon(Icons.Filled.CalendarMonth, contentDescription = null, modifier = Modifier.size(19.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("本周课表")
                }
            }
        }

        item(key = "motto") {
            Text(
                "记录，让日常有序",
                modifier = Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 6.dp),
                style = MaterialTheme.typography.labelSmall,
                letterSpacing = 2.4.sp,
                color = colors.onSurfaceVariant.copy(alpha = 0.78f),
            )
        }
    }
}

@Composable
private fun BriefingHeroCard(snapshot: TodaySnapshot, onOpen: () -> Unit, gold: Color) {
    val briefing = snapshot.briefing
    val colors = MaterialTheme.colorScheme
    Card(
        onClick = onOpen,
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(28.dp),
        colors = CardDefaults.cardColors(containerColor = colors.primary, contentColor = colors.onPrimary),
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
    ) {
        Box(Modifier.fillMaxWidth()) {
            Canvas(Modifier.matchParentSize()) {
                val baseX = size.width - 18.dp.toPx()
                val baseY = 20.dp.toPx()
                repeat(3) { index ->
                    drawCircle(
                        color = gold.copy(alpha = 0.2f - index * 0.045f),
                        radius = (58 + index * 30).dp.toPx(),
                        center = Offset(baseX, baseY),
                        style = Stroke(1.dp.toPx()),
                    )
                }
            }
            Column(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 22.dp, vertical = 20.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.width(18.dp).height(1.dp).background(gold))
                    Spacer(Modifier.width(8.dp))
                    Text(
                        "每日简报 · MORNING BRIEF",
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.SemiBold,
                        letterSpacing = 1.4.sp,
                        color = gold,
                    )
                }
                Text(
                    briefing?.headline?.ifBlank { null } ?: if (briefing == null) "今日简报，稍后即至" else "今日简报",
                    fontFamily = FontFamily.Serif,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 24.sp,
                    lineHeight = 33.sp,
                    color = colors.onPrimary,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    briefing?.overview?.ifBlank { null }
                        ?: "AI 汇总每日要闻。点开阅读今日重点，也可以查看往期简报与原文。",
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.onPrimary.copy(alpha = 0.84f),
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                )
                Row(
                    modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        briefing?.let {
                            "${formatBriefingDateLabel(it.date)} · ${it.itemCount} 条 · ${it.sourceCount} 类来源"
                        } ?: "通常每天早上更新",
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.onPrimary.copy(alpha = 0.74f),
                        modifier = Modifier.weight(1f),
                    )
                    Text(
                        if (briefing == null) "查看往期" else "阅读全文",
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                        color = colors.onPrimary,
                    )
                    Spacer(Modifier.width(5.dp))
                    Icon(
                        Icons.AutoMirrored.Filled.ArrowForward,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                        tint = colors.onPrimary,
                    )
                }
            }
        }
    }
}

@Composable
private fun DailyQuoteCard(snapshot: TodaySnapshot, expanded: Boolean, onToggle: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val reading = snapshot.reading
    Card(
        onClick = onToggle,
        modifier = Modifier
            .fillMaxWidth()
            .semantics {
                contentDescription = "每日一读：${reading.text}，${reading.author}"
                stateDescription = if (expanded) "已展开释义" else "已收起，轻触展开释义"
            },
        shape = RoundedCornerShape(26.dp),
        colors = CardDefaults.cardColors(containerColor = colors.surface),
        border = BorderStroke(1.dp, colors.outlineVariant),
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 22.dp, vertical = 18.dp),
            verticalArrangement = Arrangement.spacedBy(9.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "每日一读",
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.SemiBold,
                    letterSpacing = 1.5.sp,
                    color = colors.secondary,
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    "DAILY READING",
                    style = MaterialTheme.typography.labelSmall,
                    fontSize = 9.sp,
                    letterSpacing = 1.5.sp,
                    color = colors.onSurfaceVariant.copy(alpha = 0.75f),
                )
                Spacer(Modifier.weight(1f))
                Text(
                    if (expanded) "收起" else "展开释义",
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.primary,
                )
                Icon(
                    if (expanded) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                    tint = colors.primary,
                )
            }
            Text(
                "“",
                fontFamily = FontFamily.Serif,
                fontWeight = FontWeight.Bold,
                fontSize = 42.sp,
                lineHeight = 26.sp,
                color = Color(0xFFB8935A),
            )
            Text(
                reading.text,
                fontFamily = FontFamily.Serif,
                fontWeight = FontWeight.Medium,
                fontSize = 21.sp,
                lineHeight = 33.sp,
                color = colors.onSurface,
                maxLines = if (expanded) Int.MAX_VALUE else 3,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                "— ${reading.author} · ${reading.source}",
                style = MaterialTheme.typography.labelMedium,
                color = colors.onSurfaceVariant,
            )
            AnimatedVisibility(visible = expanded) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    HorizontalDivider(Modifier.padding(top = 2.dp), color = colors.outlineVariant)
                    Text(
                        "释义",
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.SemiBold,
                        letterSpacing = 1.4.sp,
                        color = colors.secondary,
                    )
                    Text(
                        reading.meaning,
                        style = MaterialTheme.typography.bodyMedium,
                        color = colors.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

@Composable
private fun NextActionPanel(todo: TodoItem?, onOpenTodo: (String) -> Unit, onCreateTodo: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    if (todo != null) {
        Card(
            onClick = { onOpenTodo(todo.id) },
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(22.dp),
            colors = CardDefaults.cardColors(containerColor = colors.surface),
            border = BorderStroke(1.dp, colors.outlineVariant),
            elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 16.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                Box(
                    Modifier.width(3.dp).height(54.dp).background(colors.primary, RoundedCornerShape(2.dp)),
                )
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        "下一件事",
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.SemiBold,
                        letterSpacing = 1.2.sp,
                        color = colors.primary,
                    )
                    Text(
                        todo.title,
                        fontFamily = FontFamily.Serif,
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 20.sp,
                        lineHeight = 28.sp,
                        color = colors.onSurface,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    val due = todo.dueText.ifBlank { todo.dueDate.orEmpty() }
                    if (due.isNotBlank()) {
                        Text(due, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                    }
                }
                Icon(
                    Icons.AutoMirrored.Filled.ArrowForward,
                    contentDescription = null,
                    modifier = Modifier.size(20.dp),
                    tint = colors.onSurfaceVariant,
                )
            }
        }
    } else {
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(22.dp),
            color = colors.surface,
            border = BorderStroke(1.dp, colors.outlineVariant),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Text("今天没有排队的待办", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                    Text(
                        "想到什么，就记下一件。",
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.onSurfaceVariant,
                    )
                }
                TextButton(onClick = onCreateTodo, modifier = Modifier.heightIn(min = 48.dp)) {
                    Text("新建一项")
                }
            }
        }
    }
}
