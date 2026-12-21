package com.meetingnotes.app.course

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.database.ContentObserver
import android.os.Handler
import android.os.Looper
import android.provider.CalendarContract
import android.provider.CalendarContract.Calendars
import android.provider.CalendarContract.Instances
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.*
import java.time.*
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit

private val china = ZoneId.of("Asia/Shanghai")
private val hm = DateTimeFormatter.ofPattern("HH:mm")

internal data class CalendarLessonChanges(val added: Int, val missing: Int)

private data class CalendarLessonKey(
    val date: String, val title: String, val start: String, val end: String, val location: String,
)

/** Unknown clock times cannot support a definite added/missing count. */
internal fun compareCalendarLessons(saved: Semester, updated: List<Lesson>): CalendarLessonChanges? {
    val previous = saved.rows.map { it.resolvedFor(saved.periods) }
    if (previous.any { !it.hasClockTime } || updated.any { !it.hasClockTime }) return null
    fun key(lesson: Lesson) = CalendarLessonKey(lesson.date, lesson.title, lesson.start, lesson.end, lesson.location)
    val old = previous.map(::key).toSet()
    val current = updated.map(::key).toSet()
    return CalendarLessonChanges((current - old).size, (old - current).size)
}

internal fun calendarLesson(first: LocalDate, weeks: Int, begin: Long, end: Long, name: String, place: String): Lesson? {
    val start = Instant.ofEpochMilli(begin).atZone(china)
    val finish = Instant.ofEpochMilli(end).atZone(china)
    val day = start.toLocalDate()
    val offset = ChronoUnit.DAYS.between(first, day)
    if (offset !in 0L until 7L * weeks || day != finish.toLocalDate() || start.format(hm) >= finish.format(hm)) return null
    fun clean(s: String) = s.map { if (it.isISOControl()) ' ' else it }.joinToString("").trim()
    val title = clean(name)
    if (title.isBlank()) return null
    require(title.length <= 512 && place.length <= 512)
    return Lesson(title, day.toString(), start.format(hm), finish.format(hm), clean(place), "", (offset / 7).toInt() + 1)
}

private fun readLessons(context: Context, id: Long, first: LocalDate, weeks: Int): List<Lesson> {
    val uri = Instances.CONTENT_URI.buildUpon()
    for (day in listOf(first, first.plusWeeks(weeks.toLong()))) {
        ContentUris.appendId(uri, day.atStartOfDay(china).toInstant().toEpochMilli())
    }
    val projection = arrayOf(Instances.BEGIN, Instances.END, Instances.TITLE, Instances.EVENT_LOCATION)
    val output = linkedSetOf<Lesson>()
    val filter = "${Instances.CALENDAR_ID}=? AND ${Instances.VISIBLE}=1 AND ${Instances.ALL_DAY}=0 " +
        "AND (${Instances.STATUS} IS NULL OR ${Instances.STATUS}<>${Instances.STATUS_CANCELED})"
    requireNotNull(context.contentResolver.query(uri.build(), projection, filter, arrayOf(id.toString()), null)).use { cursor ->
        while (cursor.moveToNext()) {
            calendarLesson(first, weeks, cursor.getLong(0), cursor.getLong(1), cursor.getString(2).orEmpty(), cursor.getString(3).orEmpty())?.let { output += it }
            require(output.size <= 5000)
        }
    }
    return output.sortedWith(compareBy({ it.date }, { it.start }, { it.title }))
}

@Composable
internal fun CalendarImport(saved: Semester?, onClose: () -> Unit, onPreview: (Semester) -> Unit) {
    val context = LocalContext.current
    val resolver = context.contentResolver
    var first by remember { mutableStateOf(saved?.monday.orEmpty()) }
    var weeks by remember { mutableStateOf((saved?.weeks ?: 18).toString()) }
    var calendars by remember { mutableStateOf(listOf<Pair<Long, String>>()) }
    var selected by remember { mutableStateOf<Long?>(null) }
    var result by remember { mutableStateOf<Semester?>(null) }
    var status by remember { mutableStateOf("") }
    var revision by remember { mutableIntStateOf(0) }
    var granted by remember { mutableStateOf(false) }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        granted = ok
        if (!ok) status = "未授权读取日历，仍可使用课表文件。"
    }
    LaunchedEffect(granted) {
        if (!granted) return@LaunchedEffect
        try {
            calendars = withContext(Dispatchers.IO) {
                val fields = arrayOf(Calendars._ID, Calendars.CALENDAR_DISPLAY_NAME)
                requireNotNull(resolver.query(Calendars.CONTENT_URI, fields, "${Calendars.VISIBLE}=1", null, null)).use { cursor ->
                    buildList { while (cursor.moveToNext()) add(cursor.getLong(0) to cursor.getString(1).orEmpty()) }
                }
            }
            status = if (calendars.isEmpty()) "未找到可见日历。请先检查学校是否已同步课表。" else "请选择仅包含课程的日历。"
        } catch (e: CancellationException) { throw e } catch (_: Exception) { status = "日历读取失败，请核对权限。" }
    }
    DisposableEffect(selected) {
        val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) { result = null; revision++ }
        }
        val watching = selected != null && runCatching {
            resolver.registerContentObserver(CalendarContract.CONTENT_URI, true, observer)
        }.isSuccess
        onDispose { if (watching) resolver.unregisterContentObserver(observer) }
    }
    LaunchedEffect(selected, first, weeks, revision) {
        result = null
        val id = selected ?: return@LaunchedEffect
        val monday = first
        val requestedRevision = revision
        val start = runCatching { LocalDate.parse(monday) }.getOrNull()
        val count = weeks.toIntOrNull()
        if (start == null || first.length != 10 || start.dayOfWeek != DayOfWeek.MONDAY || count == null || count !in 1..53) {
            status = "请填写首周周一和 1 至 53 周的学期长度。"
            return@LaunchedEffect
        }
        status = "正在读取课程…"
        delay(450)
        try {
            val lessons = withContext(Dispatchers.IO) { readLessons(context, id, start, count) }
            // A change may arrive just before Compose cancels this query on recomposition.
            if (selected != id || first != monday || weeks.toIntOrNull() != count || revision != requestedRevision) return@LaunchedEffect
            if (lessons.isEmpty()) { status = "未找到可用课次。原课表保持不变。"; return@LaunchedEffect }
            result = Semester(1, monday, count, lessons)
            status = "读取到 "+lessons.size+" 次安排。确认前请检查有无普通会议。"
            if (saved?.monday == first && saved.weeks == count) {
                val changes = compareCalendarLessons(saved, lessons)
                status += if (changes == null) " 部分课程尚未确认上课钟点，暂不比较新增与未见，请逐项核对。"
                    else " 比原表新增 ${changes.added} 次，未见 ${changes.missing} 次。未见不代表已取消。"
            }
        } catch (e: CancellationException) { throw e } catch (_: Exception) { status = "读取失败，请检查日历权限或使用课表文件。" }
    }
    AlertDialog(onDismissRequest = onClose, title = { Text("读取本机课程日历") }, text = {
        Column(Modifier.verticalScroll(rememberScrollState())) {
            Text("仅在此窗口核对所选日历变化，不上传。按北京时间读取单日定时安排，跳过全天、跨日、无标题和已取消的事件。导入后是本地快照。")
            OutlinedTextField(first, { first = it; result = null }, label = { Text("首周周一，如 2026-09-07") }, singleLine = true)
            OutlinedTextField(weeks, { weeks = it; result = null }, label = { Text("教学周数") }, singleLine = true)
            if (!granted) TextButton(onClick = { ask.launch(Manifest.permission.READ_CALENDAR) }) { Text("授权并列出日历") }
            calendars.forEach { (id, name) ->
                TextButton(onClick = { selected = id; result = null; revision++ }) { Text((if (selected == id) "✓ " else "") + name + " · " + id) }
            }
            Text(status)
        }
    }, confirmButton = { TextButton(enabled = result != null, onClick = { result?.let(onPreview) }) { Text("预览整学期") } },
        dismissButton = { TextButton(onClick = onClose) { Text("取消") } })
}
