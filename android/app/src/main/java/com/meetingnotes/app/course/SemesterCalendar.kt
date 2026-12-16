package com.meetingnotes.app.course

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ChevronLeft
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.EventBusy
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.WarningAmber
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.time.LocalDate
import java.time.DayOfWeek
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

internal data class SemesterDay(val date: LocalDate, val lessons: List<Lesson>)

/** Returns the teaching week containing [date], or null when it falls outside this term. */
internal fun Semester.weekContaining(date: LocalDate): Int? {
    val first = LocalDate.parse(monday)
    val dayOffset = java.time.temporal.ChronoUnit.DAYS.between(first, date)
    if (dayOffset < 0 || dayOffset >= weeks.toLong() * 7L) return null
    return (dayOffset / 7L + 1L).toInt()
}

internal fun Semester.daysForWeek(week: Int): List<SemesterDay> {
    require(week in 1..weeks)
    val firstDay = LocalDate.parse(monday).plusWeeks((week - 1).toLong())
    val lessonsByDate = rows.asSequence()
        .filter { it.week == week }
        .groupBy { it.date }
    return (0..6).map { offset ->
        val date = firstDay.plusDays(offset.toLong())
        SemesterDay(date, lessonsByDate[date.toString()].orEmpty().sortedBy { it.start })
    }
}

internal fun conflictingLessonIndexes(lessons: List<Lesson>): Set<Int> {
    if (lessons.size < 2) return emptySet()
    val ordered = lessons.mapIndexed { index, lesson -> index to lesson }
        .sortedBy { it.second.start }
    val conflicts = mutableSetOf<Int>()
    var clusterStart = 0
    var furthestEnd = ordered.first().second.end
    for (position in 1 until ordered.size) {
        val (originalIndex, lesson) = ordered[position]
        if (lesson.start < furthestEnd) {
            for (member in clusterStart until position) conflicts += ordered[member].first
            conflicts += originalIndex
            if (lesson.end > furthestEnd) furthestEnd = lesson.end
        } else {
            clusterStart = position
            furthestEnd = lesson.end
        }
    }
    return conflicts
}

@Composable
internal fun SemesterWeekView(
    term: Semester,
    week: Int,
    selectedDay: Int,
    today: LocalDate,
    modifier: Modifier = Modifier,
    onWeekChange: (Int) -> Unit,
    onDayChange: (Int) -> Unit,
) {
    val days = remember(term, week) { term.daysForWeek(week) }
    val day = days[selectedDay.coerceIn(0, 6)]
    val conflicts = remember(day.lessons) { conflictingLessonIndexes(day.lessons) }
    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        WeekOverview(term, week, days, today, onWeekChange)
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            days.forEachIndexed { index, item ->
                WeekdayTab(
                    modifier = Modifier.weight(1f),
                    day = item,
                    selected = index == selectedDay,
                    today = item.date == today,
                    onClick = { onDayChange(index) },
                )
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(
                    "星期${weekdayName(day.date)} · ${day.date.format(dayDateFormatter)}",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    if (day.date == today) "今天的安排" else "这一天的安排",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (conflicts.isNotEmpty()) {
                Surface(
                    color = MaterialTheme.colorScheme.errorContainer,
                    shape = CircleShape,
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                    ) {
                        Icon(
                            Icons.Filled.WarningAmber,
                            contentDescription = null,
                            modifier = Modifier.size(15.dp),
                            tint = MaterialTheme.colorScheme.onErrorContainer,
                        )
                        Text(
                            "时间冲突",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onErrorContainer,
                        )
                    }
                }
            }
        }
        LazyColumn(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (day.lessons.isEmpty()) {
                item(key = "empty-${day.date}") { EmptyDay() }
            } else {
                itemsIndexed(
                    items = day.lessons,
                    key = { index, lesson -> "${lesson.date}-${lesson.start}-${lesson.title}-$index" },
                ) { index, lesson ->
                    LessonCard(lesson, conflict = index in conflicts)
                }
            }
        }
    }
}

@Composable
private fun WeekOverview(
    term: Semester,
    week: Int,
    days: List<SemesterDay>,
    today: LocalDate,
    onWeekChange: (Int) -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val count = days.sumOf { it.lessons.size }
    val activeDays = days.count { it.lessons.isNotEmpty() }
    val first = days.first().date
    val last = days.last().date
    val todayWeek = term.weekAt(today)
    val todayInTerm = term.weekContaining(today) != null
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(24.dp),
        color = scheme.primaryContainer,
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(
                        "学期进度",
                        style = MaterialTheme.typography.labelMedium,
                        color = scheme.onPrimaryContainer.copy(alpha = 0.76f),
                    )
                    Text(
                        "第 $week 周",
                        style = MaterialTheme.typography.headlineSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = scheme.onPrimaryContainer,
                    )
                }
                IconButton(onClick = { onWeekChange(-1) }, enabled = week > 1) {
                    Icon(
                        Icons.Filled.ChevronLeft,
                        contentDescription = "上一周",
                        tint = if (week > 1) scheme.onPrimaryContainer else scheme.onPrimaryContainer.copy(alpha = 0.35f),
                    )
                }
                IconButton(onClick = { onWeekChange(1) }, enabled = week < term.weeks) {
                    Icon(
                        Icons.Filled.ChevronRight,
                        contentDescription = "下一周",
                        tint = if (week < term.weeks) scheme.onPrimaryContainer else scheme.onPrimaryContainer.copy(alpha = 0.35f),
                    )
                }
                if (todayInTerm && week != todayWeek) {
                    TextButton(
                        onClick = { onWeekChange(todayWeek - week) },
                        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 4.dp),
                    ) { Text("回本周", style = MaterialTheme.typography.labelMedium) }
                }
            }
            Text(
                "${first.format(dayDateFormatter)} — ${last.format(dayDateFormatter)}",
                style = MaterialTheme.typography.bodyMedium,
                color = scheme.onPrimaryContainer,
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("$count 节课程", style = MaterialTheme.typography.labelMedium, color = scheme.onPrimaryContainer)
                Text("$activeDays 天有课", style = MaterialTheme.typography.labelMedium, color = scheme.onPrimaryContainer)
                if (todayInTerm && week == todayWeek) {
                    Surface(color = scheme.surface.copy(alpha = 0.72f), shape = CircleShape) {
                        Text(
                            "本周",
                            modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp),
                            style = MaterialTheme.typography.labelSmall,
                            color = scheme.primary,
                        )
                    }
                }
            }
            LinearProgressIndicator(
                progress = { week.toFloat() / term.weeks.coerceAtLeast(1) },
                modifier = Modifier.fillMaxWidth().height(4.dp),
                color = scheme.primary,
                trackColor = scheme.onPrimaryContainer.copy(alpha = 0.12f),
            )
        }
    }
}

@Composable
private fun WeekdayTab(
    modifier: Modifier,
    day: SemesterDay,
    selected: Boolean,
    today: Boolean,
    onClick: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val background = if (selected) scheme.primaryContainer else scheme.surface
    val foreground = if (selected) scheme.onPrimaryContainer else scheme.onSurface
    Surface(
        modifier = modifier
            .height(68.dp)
            .selectable(selected = selected, role = Role.Tab, onClick = onClick)
            .semantics {
                stateDescription = buildString {
                    append(day.date.format(accessibilityDateFormatter))
                    append("，星期${weekdayName(day.date)}，${day.lessons.size} 节课")
                    if (today) append("，今天")
                    if (selected) append("，已选中")
                }
            },
        shape = RoundedCornerShape(17.dp),
        color = background,
        border = BorderStroke(
            if (today) 1.5.dp else 1.dp,
            if (today) scheme.primary else scheme.outline.copy(alpha = 0.16f),
        ),
    ) {
        Column(
            modifier = Modifier.fillMaxSize().padding(vertical = 6.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.SpaceBetween,
        ) {
            Text("周${weekdayName(day.date)}", fontSize = 11.sp, color = foreground.copy(alpha = 0.78f))
            Text(
                day.date.dayOfMonth.toString(),
                fontSize = 16.sp,
                lineHeight = 18.sp,
                fontWeight = if (selected || today) FontWeight.Bold else FontWeight.Medium,
                color = foreground,
            )
            Text(
                "${day.lessons.size}节",
                fontSize = 10.sp,
                lineHeight = 12.sp,
                color = if (day.lessons.isEmpty()) foreground.copy(alpha = 0.52f) else foreground,
            )
        }
    }
}

@Composable
private fun LessonCard(lesson: Lesson, conflict: Boolean) {
    val scheme = MaterialTheme.colorScheme
    val palette = listOf(
        scheme.primaryContainer to scheme.onPrimaryContainer,
        scheme.secondaryContainer to scheme.onSecondaryContainer,
        scheme.tertiaryContainer to scheme.onTertiaryContainer,
        scheme.surfaceVariant to scheme.onSurfaceVariant,
    )
    val (container, foreground) = palette[(lesson.title.hashCode() and Int.MAX_VALUE) % palette.size]
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = container),
        border = BorderStroke(1.dp, if (conflict) scheme.error else foreground.copy(alpha = 0.08f)),
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(13.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.Top,
        ) {
            Box(
                modifier = Modifier
                    .width(4.dp)
                    .height(64.dp)
                    .background(foreground.copy(alpha = 0.5f), CircleShape),
            )
            Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        "${lesson.start} — ${lesson.end}",
                        modifier = Modifier.weight(1f),
                        style = MaterialTheme.typography.labelMedium,
                        color = foreground.copy(alpha = 0.78f),
                    )
                    if (conflict) {
                        Surface(color = scheme.errorContainer, shape = CircleShape) {
                            Row(
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(3.dp),
                            ) {
                                Icon(
                                    Icons.Filled.WarningAmber,
                                    contentDescription = null,
                                    modifier = Modifier.size(13.dp),
                                    tint = scheme.onErrorContainer,
                                )
                                Text(
                                    "重叠",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = scheme.onErrorContainer,
                                )
                            }
                        }
                    }
                }
                Text(
                    lesson.title,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = foreground,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                if (lesson.location.isNotBlank()) {
                    IconLabel(Icons.Filled.LocationOn, lesson.location, foreground)
                }
                if (lesson.teacher.isNotBlank()) {
                    IconLabel(Icons.Filled.Person, lesson.teacher, foreground)
                }
            }
        }
    }
}

@Composable
private fun IconLabel(icon: androidx.compose.ui.graphics.vector.ImageVector, text: String, foreground: Color) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        Icon(icon, contentDescription = null, modifier = Modifier.size(14.dp), tint = foreground.copy(alpha = 0.7f))
        Text(
            text,
            style = MaterialTheme.typography.bodySmall,
            color = foreground.copy(alpha = 0.86f),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun EmptyDay() {
    Column(
        modifier = Modifier.fillMaxWidth().padding(vertical = 32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Surface(color = MaterialTheme.colorScheme.surfaceVariant, shape = CircleShape) {
            Icon(
                Icons.Filled.EventBusy,
                contentDescription = null,
                modifier = Modifier.padding(14.dp).size(24.dp),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Text("这一天没有课程", style = MaterialTheme.typography.titleSmall)
        Text(
            "选择其他日期，查看本周安排",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

internal fun weekdayName(date: LocalDate): String = "一二三四五六日"[date.dayOfWeek.value - 1].toString()

private val dayDateFormatter = DateTimeFormatter.ofPattern("M月d日", Locale.SIMPLIFIED_CHINESE)
private val accessibilityDateFormatter = DateTimeFormatter.ofPattern("yyyy年M月d日", Locale.SIMPLIFIED_CHINESE)

@Composable
internal fun CourseUiPreviewScreen() {
    val today = LocalDate.now(ZoneId.of("Asia/Shanghai"))
    val monday = today.with(DayOfWeek.MONDAY)
    val day = today.toString()
    val term = remember(today) {
        Semester(
            version = 1,
            monday = monday.toString(),
            weeks = 16,
            rows = listOf(
                Lesson("界面设计基础", day, "08:00", "09:40", "设计楼 302", "林老师", 1),
                Lesson("移动应用开发", day, "09:20", "10:50", "实验楼 408", "陈老师", 1),
                Lesson("数据结构", day, "13:30", "15:05", "理科楼 206", "周老师", 1),
                Lesson("交互原型", monday.toString(), "10:00", "11:40", "A201", "王老师", 1),
                Lesson("软件测试", monday.plusDays(1).toString(), "14:00", "15:40", "B203", "赵老师", 1),
                Lesson("通识讲座", monday.plusDays(3).toString(), "09:00", "10:30", "图书馆报告厅", "", 1),
                Lesson("口语表达", monday.plusDays(4).toString(), "10:10", "11:50", "教学楼 501", "孙老师", 1),
                Lesson("项目研习", monday.plusWeeks(1).plusDays(2).toString(), "15:00", "16:40", "创新中心", "李老师", 2),
            ),
        )
    }
    val weekState = remember(term) { mutableIntStateOf(term.weekAt(today)) }
    val dayState = remember(term) { mutableIntStateOf(today.dayOfWeek.value - 1) }

    Column(
        modifier = Modifier.fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .windowInsetsPadding(WindowInsets.safeDrawing)
            .padding(horizontal = 16.dp),
    ) {
        Column(Modifier.padding(top = 10.dp, bottom = 2.dp)) {
            Text("学期课表", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
            Text(
                "设备预览 · 合成数据，不会写入本机课表",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        SemesterWeekView(
            term = term,
            week = weekState.intValue,
            selectedDay = dayState.intValue,
            today = today,
            modifier = Modifier.weight(1f).padding(top = 10.dp, bottom = 8.dp),
            onWeekChange = { amount ->
                weekState.intValue = (weekState.intValue + amount).coerceIn(1, term.weeks)
            },
            onDayChange = { dayState.intValue = it },
        )
    }
}
