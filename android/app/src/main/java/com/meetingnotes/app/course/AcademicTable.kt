package com.meetingnotes.app.course

import java.text.Normalizer
import java.time.DayOfWeek
import java.time.LocalDate
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

private const val MAX_TABLE_BYTES = 2 * 1024 * 1024
private const val MAX_TABLE_ROWS = 5001
private const val MAX_COLUMNS = 64

/** Keep embedded delimiters and doubled quotes. Reject malformed cells instead of shifting columns. */
internal fun splitAcademicText(text: String): List<List<String>> {
    require(text.length <= MAX_TABLE_BYTES && text.encodeToByteArray().size <= MAX_TABLE_BYTES) { "课表超过 2 MiB" }
    val source = text.removePrefix("\uFEFF").replace("\r\n", "\n").replace('\r', '\n')
    val header = source.lineSequence().firstOrNull { it.isNotBlank() } ?: errorTable("请粘贴含表头的学期课表")
    val delimiter = when {
        '\t' in header -> '\t'
        ',' in header -> ','
        '，' in header -> '，'
        else -> errorTable("请选择课程明细表，列之间用制表符或逗号分隔")
    }
    val rows = mutableListOf<List<String>>()
    var row = mutableListOf<String>()
    val cell = StringBuilder()
    var quoted = false
    var closed = false
    var line = 1
    var i = 0
    while (i <= source.length) {
        val c = source.getOrElse(i++) { '\n' }
        when {
            quoted && c == '"' && source.getOrNull(i) == '"' -> { cell.append('"'); i++ }
            quoted && c == '"' -> { quoted = false; closed = true }
            quoted -> cell.append(c)
            c == delimiter || c == '\n' -> {
                require(row.size < MAX_COLUMNS) { "课表第 $line 行超过 64 列" }
                row.add(cell.toString().trim())
                cell.clear()
                closed = false
                if (c == '\n') {
                    if (row.any { it.isNotBlank() }) rows.add(row)
                    require(rows.size <= MAX_TABLE_ROWS) { "课程明细超过 5000 行" }
                    row = mutableListOf()
                }
            }
            closed -> require(c.isWhitespace()) { "课表第 $line 行引号后应为分隔符" }
            c == '"' -> {
                require(cell.isBlank()) { "课表第 $line 行引号不匹配" }
                cell.clear()
                quoted = true
            }
            else -> cell.append(c)
        }
        if (c == '\n') line++
        require(cell.length <= 512) { "课表第 $line 行有单元格超过 512 字" }
    }
    require(!quoted) { "课表末尾缺少配对引号" }
    return rows
}

private fun errorTable(message: String): Nothing = throw IllegalArgumentException(message)
private fun normalized(value: String) = Normalizer.normalize(value.trim(), Normalizer.Form.NFKC)
private val weekdayPattern = Regex("(?:周|星期|礼拜)?([一二三四五六日天1-7])")
private val clockPattern = Regex("(?:[01]?[0-9]|2[0-3]):[0-5][0-9]")
private val sectionPattern = Regex("第?([0-9]{1,2})(?:[-~至—–]([0-9]{1,2}))?节?")
private val weekPattern = Regex("第?([0-9]{1,2})(?:[-~至—–]([0-9]{1,2}))?周?(?:([单双])周?|[(]([单双])周?[)]周?)?")
private val gaps = Regex("\\s+")
private val splitNumber = Regex("[0-9]\\s+[0-9]")
private val aliases = mapOf(
    "课程名称" to "课程", "课程名" to "课程", "科目" to "课程", "星期几" to "星期", "上课星期" to "星期",
    "上课周次" to "周次", "教学周" to "周次", "上课节次" to "节次", "课节" to "节次",
    "开始时间" to "开始", "上课时间" to "开始", "结束时间" to "结束", "下课时间" to "结束",
    "教室" to "地点", "上课教室" to "地点", "上课地点" to "地点", "任课教师" to "教师",
    "授课教师" to "教师", "教师姓名" to "教师", "老师" to "教师", "单双" to "单双周",
)

private fun expandWeeks(spec: String, total: Int, oddEven: String): Set<Int> {
    val selected = mutableSetOf<Int>()
    val parity = when (normalized(oddEven)) {
        "", "每周", "全周", "全部" -> ""
        "单", "单周" -> "单"
        "双", "双周" -> "双"
        else -> errorTable("单双周列请填单周、双周或每周")
    }
    val input = normalized(spec)
    require(!splitNumber.containsMatchIn(input)) { "请用顿号分隔多个周次" }
    for (token in input.replace(gaps, "").split(',', '、', ';')) {
        val part = when (token) {
            "每周", "全周" -> "1-$total"
            "单周", "双周" -> "1-$total$token"
            else -> token
        }
        val match = weekPattern.matchEntire(part) ?: errorTable("周次请填 1-16、1-16单周 或 1-8、10-16 等格式")
        val (_, from, to, plain, bracket) = match.groupValues
        val a = from.toInt()
        val b = to.toIntOrNull() ?: a
        require(a in 1..b && b <= total) { "请检查周次顺序和教学周数，范围应为 1 至 $total 周" }
        val mode = (plain + bracket).ifEmpty { parity }
        require(parity.isEmpty() || mode == parity) { "单双周列与周次不一致" }
        val matches = (a..b).filter { mode.isEmpty() || (mode == "单") == (it % 2 == 1) }
        require(matches.isNotEmpty()) { "单双周与周次范围不匹配" }
        selected.addAll(matches)
    }
    return selected
}

private fun timeRange(begin: String, end: String): Pair<String, String> {
    fun clock(value: String): String {
        val time = normalized(value)
        require(clockPattern.matches(time)) { "起止时间请用 24 小时制，如 08:30" }
        return time.padStart(5, '0')
    }
    val result = clock(begin) to clock(end)
    require(result.first < result.second) { "结束时间应晚于开始时间" }
    return result
}

private fun parsePeriods(periods: String): List<Pair<String, String>> {
    require(periods.length <= 4096) { "作息表过长" }
    if (periods.isBlank()) return emptyList()
    var previous = ""
    return periods.trim().lines().mapIndexed { i, row ->
        val times = normalized(row).split('-', '~', '至', '—', '–')
        val range = if (times.size == 2) runCatching { timeRange(times[0], times[1]) }.getOrNull() else null
        val index = i + 1
        requireNotNull(range) { "作息第 $index 节请填 08:00-08:45，每行一节，中间不留空行" }
        require(range.first >= previous) { "作息第 $index 节与前一节重叠或顺序错误" }
        previous = range.second
        range
    }
}

internal fun readSchoolPeriods(text: String): List<SchoolPeriod> =
    parsePeriods(text).map { SchoolPeriod(it.first, it.second) }

private data class TableLessonTime(val start: String, val end: String, val periodStart: Int? = null, val periodEnd: Int? = null)

private fun lessonTime(section: String, begin: String, end: String): TableLessonTime {
    val explicit = if (begin.isNotBlank() || end.isNotBlank()) timeRange(begin, end) else null
    if (section.isBlank()) return explicit?.let { TableLessonTime(it.first, it.second) } ?: errorTable("请填写上课时间或节次")
    val input = normalized(section)
    require(!splitNumber.containsMatchIn(input)) { "连续节次请用短横线连接" }
    val match = sectionPattern.matchEntire(input.replace(gaps, "")) ?: errorTable("节次请填 1 或 1-2，非连续节次请分行")
    val a = match.groupValues[1].toInt()
    val b = match.groupValues[2].toIntOrNull() ?: a
    require(a in 1..b && b <= 30) { "节次范围应为 1 至 30 节" }
    return TableLessonTime(explicit?.first.orEmpty(), explicit?.second.orEmpty(), a, b)
}

internal fun parseAcademicTable(rows: List<List<String>>, first: LocalDate, weeks: Int, periods: String): Semester {
    require(weeks in 1..53) { "教学周数须为 1 至 53 周" }
    require(first.dayOfWeek == DayOfWeek.MONDAY && first.year in 1..9998) { "请填写第一教学周的周一" }
    require(rows.size in 2..MAX_TABLE_ROWS) { "需要表头及 1 至 5000 行课程明细" }
    require(rows.all { it.size <= MAX_COLUMNS && it.all { field -> field.length <= 512 } }) { "课表最多 64 列，每格最多 512 字" }
    require(rows.sumOf { it.sumOf { field -> field.length } } <= MAX_TABLE_BYTES) { "课表内容过长" }
    val keys = rows.first().map { normalized(it.removePrefix("\uFEFF")).let { key -> aliases[key] ?: key } }
    require(keys.containsAll(listOf("课程", "星期", "周次")) && ("节次" in keys || ("开始" in keys && "结束" in keys))) {
        "请使用课程明细表，表头包含课程、星期、周次、开始和结束，可用节次代替起止时间"
    }
    require(keys.distinct().size == keys.size && "" !in keys) { "表头有空列名或重复列名" }
    val slots = parsePeriods(periods)
    val lessons = linkedSetOf<Lesson>()
    rows.forEachIndexed { i, row ->
        if (i == 0 || row.all { it.isBlank() }) return@forEachIndexed
        val line = i + 1
        try {
            require(row.size == keys.size) { "列数与表头不符，多个周次可用顿号分隔" }
            fun field(key: String) = row.getOrNull(keys.indexOf(key)).orEmpty().trim()
            val title = field("课程")
            val location = field("地点")
            val teacher = field("教师")
            require(title.isNotBlank()) { "请填写课程名称" }
            require(listOf(title, location, teacher).all { value -> value.none { it.isISOControl() } }) { "课程、教师和地点不能含有换行或制表符" }
            val day = weekdayPattern.matchEntire(normalized(field("星期")))?.groupValues?.get(1)
                ?: errorTable("星期请填周一至周日或 1 至 7")
            val offset = day.toIntOrNull()?.minus(1) ?: "一二三四五六日".indexOf(day.replace('天', '日'))
            val time = lessonTime(field("节次"), field("开始"), field("结束"))
            for (week in expandWeeks(field("周次"), weeks, field("单双周"))) {
                val date = first.plusDays(7L * (week - 1) + offset)
                lessons.add(Lesson(title, date.toString(), time.start, time.end, location, teacher, week, time.periodStart, time.periodEnd))
                require(lessons.size <= 5000) { "整学期课次超过 5000 次" }
            }
        } catch (e: IllegalArgumentException) {
            errorTable("课表第 $line 行有误，" + e.message)
        }
    }
    require(lessons.isNotEmpty()) { "未找到课程明细" }
    val result = Semester(2, first.toString(), weeks,
        lessons.sortedWith(compareBy({ it.date }, { it.start }, { it.periodStart ?: 31 }, { it.title })),
        periods = slots.map { SchoolPeriod(it.first, it.second) })
    require(Json.encodeToString(result).encodeToByteArray().size <= MAX_TABLE_BYTES) { "展开后的课表超过 2 MiB" }
    return result
}
