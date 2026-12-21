package com.meetingnotes.app.course

import com.meetingnotes.app.ui.theme.AdaptiveShape

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ViewList
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

private val shortDate = DateTimeFormatter.ofPattern("M月d日", Locale.SIMPLIFIED_CHINESE)
private val weekDate = DateTimeFormatter.ofPattern("M.d", Locale.SIMPLIFIED_CHINESE)
private val fullDate = DateTimeFormatter.ofPattern("M月d日 EEEE", Locale.SIMPLIFIED_CHINESE)
private val campusZone = ZoneId.of("Asia/Shanghai")

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SemesterWeekView(
    term: Semester,
    week: Int,
    selectedDay: Int,
    today: LocalDate,
    modifier: Modifier = Modifier,
    onWeekChange: (Int) -> Unit,
    onDayChange: (Int) -> Unit,
    previewScenario: String = "",
    timezone: ZoneId = campusZone,
    onExportWeek: (Int) -> Unit = {},
) {
    val days = remember(term, week) { term.daysForWeek(week) }
    val grid = remember(term) { buildPeriodTimetable(term) }
    val largeText = LocalDensity.current.fontScale >= 1.3f
    val narrowPhone = LocalConfiguration.current.screenWidthDp < 400
    var agenda by rememberSaveable(term.monday, term.weeks) {
        mutableStateOf(previewScenario.endsWith("agenda") || narrowPhone)
    }
    var expanded by rememberSaveable { mutableStateOf(largeText || previewScenario == "expanded") }
    var weekPicker by remember { mutableStateOf(previewScenario == "weeks") }
    var detail by remember(term, week) { mutableStateOf<List<PeriodTimetableBlock>?>(
        when (previewScenario) {
            "detail", "sections-detail" -> days.firstNotNullOfOrNull { grid.days[it.date.toString()]?.takeIf { blocks -> blocks.isNotEmpty() } }?.take(1)
            "conflict-detail" -> groupPeriodBlocks(grid.days[days[2].date.toString()].orEmpty()).firstOrNull()?.blocks
            else -> null
        }) }
    val schemes = courseColors(term)
    val selected = selectedDay.coerceIn(0, 6)
    val conflictCount = remember(days, grid) { days.sumOf { day ->
        grid.days[day.date.toString()].orEmpty().count { it.conflictCount > 0 }
    } }

    Column(modifier, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        WeekControl(term, week, days, today, { weekPicker = true }, onWeekChange, onExport = { onExportWeek(week) })
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Surface(shape = CircleShape, color = MaterialTheme.colorScheme.surfaceVariant) {
                Row(Modifier.padding(3.dp)) {
                    ViewMode("周览", Icons.Filled.CalendarViewWeek, !agenda) { agenda = false }
                    ViewMode("日程", Icons.AutoMirrored.Filled.ViewList, agenda) { agenda = true }
                }
            }
            Spacer(Modifier.weight(1f))
            if (!agenda) {
                TextButton(onClick = { expanded = !expanded }, modifier = Modifier.heightIn(min = 48.dp), contentPadding = PaddingValues(horizontal = 10.dp)) {
                    Icon(if (expanded) Icons.Filled.ZoomInMap else Icons.Filled.ZoomOutMap, null, Modifier.size(16.dp))
                    Spacer(Modifier.width(5.dp))
                    Text(if (expanded) "收起" else "放大", style = MaterialTheme.typography.labelMedium)
                }
            } else {
                Text("${grid.days[days[selected].date.toString()].orEmpty().size} 门课程", style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        if (agenda) {
            val dateScroll = rememberScrollState()
            val dayWidth = maxOf(48.dp, 52.dp * LocalDensity.current.fontScale.coerceAtLeast(1f))
            Row(Modifier.fillMaxWidth().horizontalScroll(dateScroll)) {
                days.forEachIndexed { index, day ->
                    DayHeading(day, day.date == today, index == selected,
                        Modifier.width(dayWidth)) { onDayChange(index) }
                }
            }
            DayAgenda(days[selected], grid, schemes, Modifier.weight(1f)) { detail = listOf(it) }
        } else {
            TimetableGrid(days, grid, today, expanded, selected, schemes, Modifier.weight(1f),
                timezone = timezone,
                onDayClick = { index -> onDayChange(index); agenda = true },
                onLessonClick = { detail = it })
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                if (conflictCount > 0) {
                    Icon(Icons.Filled.WarningAmber, null, Modifier.size(14.dp), tint = MaterialTheme.colorScheme.secondary)
                    Spacer(Modifier.width(5.dp))
                }
                Text(
                    if (conflictCount > 0) "$conflictCount 门课程同一时段 · 点课块查看全部"
                    else if (expanded) "左右滑动看整周 · 点课程查看详情" else "点课程看详情 · 点日期看当天日程",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
    if (weekPicker) {
        ModalBottomSheet(onDismissRequest = { weekPicker = false }, containerColor = MaterialTheme.colorScheme.surface) {
            Column(Modifier.padding(horizontal = 20.dp).padding(bottom = 24.dp)) {
                Text("选择教学周", style = MaterialTheme.typography.headlineSmall)
                Text("共 ${term.weeks} 周 · 从 ${LocalDate.parse(term.monday).format(shortDate)} 开始",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 5.dp, bottom = 16.dp))
                val counts = remember(term) { term.rows.groupingBy { it.week }.eachCount() }
                LazyVerticalGrid(columns = GridCells.Adaptive(70.dp), modifier = Modifier.heightIn(max = 420.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    items((1..term.weeks).toList()) { target ->
                        val current = term.weekContaining(today) == target
                        Surface(
                            onClick = { onWeekChange(target - week); weekPicker = false },
                            color = if (target == week) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceVariant,
                            contentColor = if (target == week) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface,
                            shape = AdaptiveShape(RoundedCornerShape(16.dp)),
                        ) {
                            Column(Modifier.padding(vertical = 12.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                                Text("第 $target 周", style = MaterialTheme.typography.labelLarge)
                                Text(if (current) "本周" else "${counts[target] ?: 0} 次课",
                                    style = MaterialTheme.typography.labelSmall, modifier = Modifier.padding(top = 4.dp))
                            }
                        }
                    }
                }
            }
        }
    }
    detail?.let { blocks ->
        LessonDetails(grid, blocks, schemes,
            onDismiss = { detail = null }, onDay = {
                onDayChange(LocalDate.parse(blocks.first().date).dayOfWeek.value - 1)
                agenda = true
                detail = null
            })
    }
}

@Composable
private fun WeekControl(term: Semester, week: Int, days: List<SemesterDay>, today: LocalDate,
                        onPick: () -> Unit, onWeekChange: (Int) -> Unit, onExport: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val currentWeek = term.weekContaining(today)
    Surface(shape = AdaptiveShape(RoundedCornerShape(topStart = 24.dp, topEnd = 8.dp, bottomStart = 8.dp, bottomEnd = 24.dp)),
        color = scheme.primary, contentColor = scheme.onPrimary) {
        Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 6.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Row(Modifier.weight(1f).clip(AdaptiveShape(RoundedCornerShape(12.dp))).clickable(
                role = Role.Button, onClickLabel = "选择教学周", onClick = onPick),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(week.toString().padStart(2, '0'), style = MaterialTheme.typography.headlineLarge, fontSize = 32.sp)
                Column {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("教学周", style = MaterialTheme.typography.labelMedium)
                        Icon(Icons.Filled.ExpandMore, null, Modifier.size(18.dp))
                    }
                    Text("${days.first().date.format(weekDate)} — ${days.last().date.format(weekDate)}",
                        style = MaterialTheme.typography.labelSmall, color = scheme.onPrimary.copy(alpha = .82f))
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = onExport, modifier = Modifier.size(44.dp)) {
                        Icon(Icons.Filled.Share, "导出当周课表", tint = scheme.onPrimary)
                    }
                    IconButton(onClick = { onWeekChange(-1) }, enabled = week > 1, modifier = Modifier.size(48.dp)) {
                        Icon(Icons.Filled.ChevronLeft, "上一周", tint = scheme.onPrimary.copy(alpha = if (week > 1) 1f else .3f))
                    }
                if (currentWeek != null) {
                    Text("本周", style = MaterialTheme.typography.labelSmall,
                        color = scheme.onPrimary.copy(alpha = if (week == currentWeek) .7f else 1f),
                        modifier = Modifier.heightIn(min = 48.dp).clip(CircleShape).clickable(role = Role.Button, onClickLabel = "回到本周") {
                            onWeekChange(currentWeek - week)
                        }.padding(horizontal = 6.dp, vertical = 12.dp))
                }
                    IconButton(onClick = { onWeekChange(1) }, enabled = week < term.weeks, modifier = Modifier.size(48.dp)) {
                        Icon(Icons.Filled.ChevronRight, "下一周", tint = scheme.onPrimary.copy(alpha = if (week < term.weeks) 1f else .3f))
                    }
            }
        }
    }
}

@Composable
private fun ViewMode(label: String, icon: ImageVector, selected: Boolean, onClick: () -> Unit) {
    Surface(onClick = onClick, selected = selected, shape = CircleShape,
        color = if (selected) MaterialTheme.colorScheme.surface else Color.Transparent,
        contentColor = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant) {
        Row(Modifier.padding(horizontal = 13.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp)) {
            Icon(icon, null, Modifier.size(16.dp))
            Text(label, style = MaterialTheme.typography.labelMedium)
        }
    }
}

@Composable
private fun DayHeading(day: SemesterDay, today: Boolean, selected: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val fontScale = LocalDensity.current.fontScale.coerceAtLeast(1f)
    Column(modifier.heightIn(min = 48.dp).clip(AdaptiveShape(RoundedCornerShape(12.dp))).clickable(role = Role.Button, onClickLabel = "查看当天日程", onClick = onClick)
        .semantics(mergeDescendants = true) {
            contentDescription = "${day.date.format(fullDate)}，${day.lessons.size} 次课程"
            stateDescription = if (today) "今天" else if (selected) "已选中" else ""
        }.padding(vertical = 6.dp), horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Text("周${weekdayName(day.date)}", style = MaterialTheme.typography.labelSmall,
            color = if (today) scheme.secondary else scheme.onSurfaceVariant)
        Box(Modifier.size(27.dp * fontScale).background(
            when { today -> scheme.primary; selected -> scheme.primaryContainer; else -> Color.Transparent },
            AdaptiveShape(RoundedCornerShape(topStart = 10.dp, topEnd = 4.dp, bottomStart = 4.dp, bottomEnd = 10.dp))),
            contentAlignment = Alignment.Center) {
            Text(day.date.dayOfMonth.toString(), style = MaterialTheme.typography.titleSmall,
                color = if (today) scheme.onPrimary else scheme.onSurface, fontWeight = FontWeight.SemiBold)
        }
    }
}

private data class CourseInk(val paper: Color, val ink: Color, val accent: Color)

@Composable
private fun courseColors(term: Semester): Map<String, CourseInk> {
    val dark = MaterialTheme.colorScheme.background.luminance() < .5f
    val light = listOf(
        CourseInk(Color(0xFFDBE9DC), Color(0xFF214D39), Color(0xFF49735A)),
        CourseInk(Color(0xFFF1DCD0), Color(0xFF723E29), Color(0xFFAE6648)),
        CourseInk(Color(0xFFE3DFF0), Color(0xFF504269), Color(0xFF7B6A94)),
        CourseInk(Color(0xFFD7E8ED), Color(0xFF29515D), Color(0xFF50818C)),
        CourseInk(Color(0xFFF0E5BF), Color(0xFF645120), Color(0xFFA88A40)),
        CourseInk(Color(0xFFEEDDE0), Color(0xFF743C4D), Color(0xFFA86C7C)),
    )
    return remember(term, dark) {
        term.rows.map { it.title }.distinct().sorted().mapIndexed { index, title ->
            val palette = light[index % light.size]
            title to if (dark) CourseInk(palette.ink, palette.paper, palette.accent) else palette
        }.toMap()
    }
}

@Composable
private fun TimetableGrid(days: List<SemesterDay>, grid: PeriodTimetableGrid, today: LocalDate, expanded: Boolean,
                          selectedDay: Int,
                          colors: Map<String, CourseInk>, modifier: Modifier,
                          timezone: ZoneId,
                          onDayClick: (Int) -> Unit, onLessonClick: (List<PeriodTimetableBlock>) -> Unit) {
    val scroll = rememberScrollState()
    val horizontal = rememberScrollState()
    val density = LocalDensity.current
    val fontScale = density.fontScale.coerceAtLeast(1f)
    val rowHeight = (if (expanded) 84 else 60).dp * fontScale
    val headerHeight = 52.dp * fontScale
    val contentHeight = rowHeight * grid.slots.size + 8.dp
    var now by remember(timezone) { mutableStateOf(LocalTime.now(timezone)) }
    LaunchedEffect(timezone) {
        while (isActive) { now = LocalTime.now(timezone); delay(60_000) }
    }
    val scheme = MaterialTheme.colorScheme
    Surface(modifier, shape = AdaptiveShape(RoundedCornerShape(16.dp)), color = scheme.surface) {
        Row(Modifier.fillMaxSize()) {
            Column(Modifier.width(37.dp * fontScale).fillMaxHeight()) {
                Box(Modifier.height(headerHeight).fillMaxWidth(), contentAlignment = Alignment.Center) {
                    Text(if (grid.usesSchoolPeriods) "节次" else "时段", style = MaterialTheme.typography.labelSmall, color = scheme.onSurfaceVariant)
                }
                Box(Modifier.weight(1f).fillMaxWidth().clip(AdaptiveShape(RoundedCornerShape(0.dp)))) {
                    Column(Modifier.wrapContentHeight(Alignment.Top, unbounded = true)
                        .offset { IntOffset(0, -scroll.value) }.requiredHeight(contentHeight).fillMaxWidth()) {
                        grid.slots.forEach { slot ->
                            Column(Modifier.height(rowHeight).fillMaxWidth().padding(top = 7.dp),
                                horizontalAlignment = Alignment.CenterHorizontally) {
                                Text(slot.label, fontSize = 13.sp, lineHeight = 18.sp, fontWeight = FontWeight.SemiBold,
                                    color = scheme.onSurface)
                                if (slot.start.isNotBlank()) Text(slot.start, fontSize = 12.sp, lineHeight = 14.sp, color = scheme.onSurfaceVariant)
                                if (slot.end.isNotBlank()) Text(slot.end, fontSize = 12.sp, lineHeight = 14.sp, color = scheme.onSurfaceVariant)
                            }
                        }
                    }
                }
            }
            BoxWithConstraints(Modifier.weight(1f).fillMaxHeight()) {
                val gridWidth = if (expanded) maxOf(maxWidth, 92.dp * 7 * fontScale) else maxWidth
                Row(Modifier.fillMaxSize().horizontalScroll(horizontal)) {
                    Column(Modifier.width(gridWidth).fillMaxHeight()) {
                        Row(Modifier.height(headerHeight).fillMaxWidth()) {
                            days.forEachIndexed { index, day ->
                                DayHeading(day, day.date == today, index == selectedDay, Modifier.weight(1f)) { onDayClick(index) }
                            }
                        }
                        Box(Modifier.weight(1f).verticalScroll(scroll)) {
                            BoxWithConstraints(Modifier.fillMaxWidth().height(contentHeight)) {
                                val columnWidth = maxWidth / 7
                                val todayIndex = days.indexOfFirst { it.date == today }
                                Canvas(Modifier.fillMaxSize()) {
                                    val dayPx = size.width / 7
                                    val rowPx = rowHeight.toPx()
                                    if (todayIndex >= 0) drawRect(scheme.primaryContainer.copy(alpha = .22f),
                                        Offset(dayPx * todayIndex, 0f), Size(dayPx, size.height))
                                    for (row in 0..grid.slots.size) {
                                        val y = row * rowPx
                                        drawLine(scheme.outlineVariant.copy(alpha = .48f), Offset(0f, y), Offset(size.width, y),
                                            strokeWidth = .5.dp.toPx(),
                                            pathEffect = PathEffect.dashPathEffect(floatArrayOf(3.dp.toPx(), 5.dp.toPx())))
                                    }
                                    for (index in 1..6) drawLine(scheme.outlineVariant.copy(alpha = .24f),
                                        Offset(dayPx * index, 0f), Offset(dayPx * index, size.height), strokeWidth = .5.dp.toPx())
                                }
                                days.forEachIndexed { dayIndex, day ->
                                    val groups = remember(grid, day.date) { groupPeriodBlocks(grid.days[day.date.toString()].orEmpty()) }
                                    groups.forEach { group ->
                                        CourseBlock(group, grid, colors, expanded,
                                            Modifier.offset(x = columnWidth * dayIndex + 2.dp, y = rowHeight * group.startRow + 3.dp)
                                                .width((columnWidth - 4.dp).coerceAtLeast(1.dp))
                                                .height(rowHeight * (group.endRowExclusive - group.startRow) - 6.dp)) {
                                            onLessonClick(group.blocks)
                                        }
                                    }
                                }
                                val clock = now.format(DateTimeFormatter.ofPattern("HH:mm"))
                                val currentRow = if (grid.hasCompleteClockAxis)
                                    grid.slots.indexOfFirst { clock >= it.start && clock < it.end } else -1
                                if (todayIndex >= 0 && currentRow >= 0) {
                                    val slot = grid.slots[currentRow]
                                    val start = LocalTime.parse(slot.start).toSecondOfDay()
                                    val end = LocalTime.parse(slot.end).toSecondOfDay()
                                    val fraction = (now.toSecondOfDay() - start).toFloat() / (end - start)
                                    Canvas(Modifier.fillMaxSize()) {
                                        val dayPx = size.width / 7
                                        val y = (currentRow + fraction) * rowHeight.toPx()
                                        val x = dayPx * todayIndex
                                        drawLine(scheme.secondary, Offset(x, y), Offset(x + dayPx, y), 1.5.dp.toPx())
                                        drawCircle(scheme.secondary, 3.dp.toPx(), Offset(x + 3.dp.toPx(), y))
                                    }
                                }
                                if (days.all { it.lessons.isEmpty() }) {
                                    Text("这一周没有课程", style = MaterialTheme.typography.bodyMedium, color = scheme.onSurfaceVariant,
                                        modifier = Modifier.align(Alignment.TopCenter).padding(top = 80.dp)
                                            .background(scheme.surface.copy(alpha = .95f), CircleShape).padding(horizontal = 16.dp, vertical = 10.dp))
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun periodRangeLabel(grid: PeriodTimetableGrid, block: PeriodTimetableBlock): String {
    val slots = grid.slots.subList(block.startRow, block.endRowExclusive)
    val first = slots.first().period
    val last = slots.last().period
    return if (first != null && last != null) {
        if (first == last) "第 $first 节" else "第 $first–$last 节"
    } else if (block.hasClockTime) "${block.start}–${block.end}" else "未编号时段"
}

private fun lessonScheduleLabel(lesson: Lesson): String = when {
    lesson.hasClockTime -> "${lesson.start}–${lesson.end}"
    lesson.periodStart != null && lesson.periodEnd != null -> if (lesson.periodStart == lesson.periodEnd)
        "第 ${lesson.periodStart} 节" else "第 ${lesson.periodStart}–${lesson.periodEnd} 节"
    else -> "未编号时段"
}

@Composable
private fun CourseBlock(group: PeriodTimetableGroup, grid: PeriodTimetableGrid, colors: Map<String, CourseInk>,
                        expanded: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val block = group.blocks.first()
    val ink = colors.getValue(block.title)
    val multiple = group.blocks.size > 1
    val short = group.endRowExclusive - group.startRow == 1
    Surface(onClick = onClick, modifier = modifier.semantics(mergeDescendants = true) {
        contentDescription = group.blocks.joinToString("；") { course ->
            listOfNotNull(
                course.title,
                periodRangeLabel(grid, course),
                if (course.hasClockTime) "${course.start} 至 ${course.end}" else null,
                course.location.takeIf(String::isNotBlank)?.let { "地点 $it" },
                course.teacher.takeIf(String::isNotBlank)?.let { "教师 $it" },
            ).joinToString("，")
        } +
            if (multiple) "，同一时段有 ${group.blocks.size} 门课程，点击查看全部" else ""
        role = Role.Button
    }, color = ink.paper, contentColor = ink.ink, shape = AdaptiveShape(RoundedCornerShape(9.dp))) {
        Box(Modifier.fillMaxSize()) {
            Row(Modifier.fillMaxWidth().height(3.dp)) {
                group.blocks.forEach { course -> Box(Modifier.weight(1f).fillMaxHeight().background(colors.getValue(course.title).accent)) }
            }
            Column(Modifier.fillMaxSize().padding(horizontal = 4.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)) {
                if (multiple) {
                    Text("${group.blocks.size} 门课", fontSize = 12.sp, lineHeight = 16.sp, fontWeight = FontWeight.Bold)
                    group.blocks.take(if (short) 1 else 2).forEach { course ->
                        Text(course.title, fontSize = if (expanded) 14.sp else 12.sp,
                            lineHeight = if (expanded) 19.sp else 16.sp, fontWeight = FontWeight.SemiBold,
                            maxLines = if (short) 1 else 3, overflow = TextOverflow.Ellipsis)
                    }
                    if (!short) Text("点开查看全部", fontSize = 12.sp, lineHeight = 16.sp, color = ink.ink.copy(alpha = .75f))
                } else {
                    Text(block.title, fontSize = if (expanded) 14.sp else 12.sp, lineHeight = if (expanded) 19.sp else 16.sp,
                        fontWeight = FontWeight.SemiBold, maxLines = if (short) 2 else 4, overflow = TextOverflow.Ellipsis)
                    if (block.location.isNotBlank() && (expanded || !short)) Text(block.location, fontSize = 12.sp,
                        lineHeight = 16.sp, maxLines = if (short) 1 else 2,
                        overflow = TextOverflow.Ellipsis, color = ink.ink.copy(alpha = .85f))
                    if (expanded) {
                        Spacer(Modifier.weight(1f))
                        Text(periodRangeLabel(grid, block), fontSize = 12.sp, lineHeight = 16.sp, color = ink.ink.copy(alpha = .75f))
                    }
                }
            }
        }
    }
}

@Composable
private fun DayAgenda(day: SemesterDay, grid: PeriodTimetableGrid, colors: Map<String, CourseInk>, modifier: Modifier,
                      onLesson: (PeriodTimetableBlock) -> Unit) {
    val blocks = grid.days[day.date.toString()].orEmpty()
    LazyColumn(modifier, verticalArrangement = Arrangement.spacedBy(10.dp), contentPadding = PaddingValues(bottom = 12.dp)) {
        item {
            Text(day.date.format(fullDate), style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 4.dp, bottom = 2.dp))
        }
        if (blocks.isEmpty()) item {
            Column(Modifier.fillMaxWidth().padding(vertical = 42.dp), horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Icon(Icons.Filled.WbSunny, null, Modifier.size(36.dp), tint = MaterialTheme.colorScheme.secondary)
                Text("今天留一点空白", style = MaterialTheme.typography.headlineSmall)
                Text("这一天没有课程安排", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        items(blocks) { block ->
            val ink = colors.getValue(block.title)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Column(Modifier.width(54.dp).padding(top = 13.dp)) {
                    if (block.hasClockTime) {
                        Text(block.start, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
                        Text(block.end, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    } else Text(periodRangeLabel(grid, block), style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
                }
                Surface(onClick = { onLesson(block) }, modifier = Modifier.weight(1f), color = ink.paper, contentColor = ink.ink,
                    shape = AdaptiveShape(RoundedCornerShape(topStart = 4.dp, topEnd = 20.dp, bottomStart = 20.dp, bottomEnd = 4.dp))) {
                    Column(Modifier.padding(15.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) {
                        Text(block.title, style = MaterialTheme.typography.titleMedium)
                        Text(periodRangeLabel(grid, block), style = MaterialTheme.typography.labelSmall)
                        if (block.location.isNotBlank()) DetailLine(Icons.Filled.LocationOn, block.location)
                        if (block.teacher.isNotBlank()) DetailLine(Icons.Filled.PersonOutline, block.teacher)
                        if (block.conflictCount > 0) Text("同一时段还有课程", style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun LessonDetails(grid: PeriodTimetableGrid, blocks: List<PeriodTimetableBlock>,
                          colors: Map<String, CourseInk>, onDismiss: () -> Unit, onDay: () -> Unit) {
    ModalBottomSheet(onDismissRequest = onDismiss, containerColor = MaterialTheme.colorScheme.surface) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 22.dp).padding(bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(18.dp)) {
            if (blocks.size > 1) {
                Text("同一时段的 ${blocks.size} 门课程", style = MaterialTheme.typography.headlineSmall)
                Text("所有课程均已保留，请核对教务安排。", style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            blocks.forEachIndexed { index, block ->
                val ink = colors.getValue(block.title)
                val date = LocalDate.parse(block.date)
                val sameCourse = remember(grid, block) { grid.days.values.flatten().filter {
                    it.title == block.title && it.teacher == block.teacher && it.location == block.location &&
                        it.start == block.start && it.end == block.end && it.startRow == block.startRow &&
                        it.endRowExclusive == block.endRowExclusive && LocalDate.parse(it.date).dayOfWeek == date.dayOfWeek
                }.map { it.lessons.first().week }.distinct().sorted() }
                if (index > 0) HorizontalDivider()
                Surface(color = ink.paper, contentColor = ink.ink, shape = CircleShape) {
                    Text("第 ${block.lessons.first().week} 周 · 周${weekdayName(date)} · ${periodRangeLabel(grid, block)}",
                        style = MaterialTheme.typography.labelMedium, modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp))
                }
                Text(block.title, style = MaterialTheme.typography.headlineMedium)
                Column(verticalArrangement = Arrangement.spacedBy(13.dp)) {
                    DetailLine(Icons.Filled.Schedule,
                        (if (block.hasClockTime) "${block.start}–${block.end}" else periodRangeLabel(grid, block)) +
                            " · ${date.format(fullDate)}")
                    DetailLine(Icons.Filled.LocationOn, block.location.ifBlank { "暂未提供上课地点" })
                    DetailLine(Icons.Filled.PersonOutline, block.teacher.ifBlank { "暂未提供授课教师" })
                    DetailLine(Icons.Filled.DateRange, "上课周次  ${teachingWeekLabel(sameCourse)}")
                    if (block.lessons.size > 1) Text("已合并连续课节，原始安排为 ${block.lessons.joinToString("、") { lessonScheduleLabel(it) }}",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if (blocks.size == 1 && block.conflictCount > 0) Text("同一时段还有其他课程，可在当天日程中查看。",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.secondary)
            }
            FilledTonalButton(onClick = onDay, modifier = Modifier.fillMaxWidth()) { Text("查看当天日程") }
        }
    }
}

@Composable
private fun DetailLine(icon: ImageVector, text: String) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.Top) {
        Icon(icon, null, Modifier.size(18.dp))
        Text(text, style = MaterialTheme.typography.bodyMedium)
    }
}

private fun teachingWeekLabel(weeks: List<Int>): String {
    if (weeks.isEmpty()) return ""
    val groups = mutableListOf<String>()
    var start = weeks.first()
    var end = start
    fun appendGroup() { groups += if (start == end) "$start" else "$start–$end" }
    weeks.drop(1).forEach { next ->
        if (next == end + 1) end = next else { appendGroup(); start = next; end = next }
    }
    appendGroup()
    return "第 ${groups.joinToString("、")} 周"
}

/** Synthetic data for on-device visual checks. Never reads or writes the saved semester. */
@Composable
internal fun CourseUiPreviewScreen(scenario: String = "week") {
    if (scenario == "dark" || scenario.endsWith("-dark")) {
        com.meetingnotes.app.ui.theme.MeetingTheme(darkTheme = true) { CourseUiPreviewScreen(if (scenario == "dark") "week" else scenario.removeSuffix("-dark")) }
        return
    }
    if (scenario == "large" || scenario.endsWith("-large")) {
        val density = LocalDensity.current
        CompositionLocalProvider(LocalDensity provides Density(density.density, 1.5f)) { CourseUiPreviewScreen(if (scenario == "large") "week" else scenario.removeSuffix("-large")) }
        return
    }
    val today = LocalDate.now(campusZone)
    val monday = today.with(DayOfWeek.MONDAY).minusWeeks(2)
    val baseTerm = remember(today) {
        val courses = listOf(
            Triple(0, "08:10" to "08:55", "交互设计基础" to "设计楼 302"),
            Triple(0, "09:05" to "09:50", "交互设计基础" to "设计楼 302"),
            Triple(0, "14:00" to "15:40", "视觉叙事" to "艺术楼 201"),
            Triple(1, "08:10" to "09:50", "数据结构" to "理科楼 206"),
            Triple(1, "10:10" to "11:50", "大学英语" to "教学楼 501"),
            Triple(2, "08:10" to "09:50", "移动应用开发" to "实验楼 408"),
            Triple(2, "09:05" to "10:55", "项目研习" to "创新中心"),
            Triple(2, "14:00" to "15:40", "交互设计基础" to "设计楼 302"),
            Triple(3, "10:10" to "11:50", "视觉叙事" to "艺术楼 201"),
            Triple(3, "14:00" to "15:40", "数据结构" to "理科楼 206"),
            Triple(4, "08:10" to "09:50", "大学英语" to "教学楼 501"),
            Triple(4, "16:00" to "17:40", "体育与健康" to "东区田径场"),
            Triple(5, "10:10" to "11:50", "通识讲座" to "图书馆报告厅"),
        )
        Semester(1, monday.toString(), 18, (1..18).flatMap { week ->
            if (week == 4) emptyList() else courses.map { course ->
                Lesson(course.third.first, monday.plusWeeks((week - 1).toLong()).plusDays(course.first.toLong()).toString(),
                    course.second.first, course.second.second, course.third.second, listOf("林老师", "陈老师", "周老师")[Math.floorMod(course.third.first.hashCode(), 3)], week)
            }
        }, periods = listOf(
            "08:10" to "08:55", "09:05" to "09:50", "10:10" to "10:55", "11:05" to "11:50",
            "14:00" to "14:45", "14:55" to "15:40", "16:00" to "16:45", "16:55" to "17:40",
            "19:00" to "19:45", "19:55" to "20:40",
        ).map { SchoolPeriod(it.first, it.second) })
    }
    val term = remember(baseTerm, scenario) {
        if (scenario.startsWith("sections")) baseTerm.copy(version = 2, rows = baseTerm.rows.map { lesson ->
            val first = baseTerm.periods.indexOfFirst { it.start == lesson.start }
            val last = baseTerm.periods.indexOfLast { it.end == lesson.end }
            check(first >= 0 && last >= first)
            lesson.copy(start = "", end = "", periodStart = first + 1, periodEnd = last + 1)
        }, periods = emptyList()) else baseTerm
    }
    var week by remember { mutableIntStateOf(if (scenario == "empty") 4 else 3) }
    var day by remember { mutableIntStateOf(if (scenario == "merged-agenda") 0 else today.dayOfWeek.value - 1) }
    var importing by remember { mutableStateOf(scenario == "import" || scenario == "import-result") }
    if (importing) AcademicImportDialog(term, true, { importing = false }, previewResult = scenario == "import-result") { _, _ -> importing = false }
    var periods by remember { mutableStateOf(scenario == "periods") }
    if (periods) SchoolPeriodEditor(term.periods, { periods = false }) { periods = false }
    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).safeDrawingPadding().padding(horizontal = 16.dp)) {
        Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("课表", style = MaterialTheme.typography.headlineMedium, color = MaterialTheme.colorScheme.onBackground)
                Text("设备预览 · 合成课程", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            FilledTonalButton(onClick = { importing = true }) { Icon(Icons.Filled.Add, null, Modifier.size(17.dp)); Spacer(Modifier.width(4.dp)); Text("导入") }
        }
        SemesterWeekView(term, week, day, today, Modifier.weight(1f).padding(bottom = 12.dp),
            onWeekChange = { week = (week + it).coerceIn(1, term.weeks) }, onDayChange = { day = it }, previewScenario = scenario)
    }
}
