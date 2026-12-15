package com.meetingnotes.app.course

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.format.ResolverStyle
import java.time.temporal.ChronoUnit
import java.util.Locale

private val beijing = ZoneId.of("Asia/Shanghai")
private val timestamp = DateTimeFormatter.ofPattern("uuuuMMdd'T'HHmm[ss]", Locale.ROOT)
    .withResolverStyle(ResolverStyle.STRICT)
private const val badCalendar = "ICS 文件不完整或格式错误，请重新导出整学期课表。"
private const val badRule = "暂不支持此重复或调课规则，请导出逐次列出课程的 ICS 或表格。"

private fun zone(name: String): ZoneId = when (name.trim('"').uppercase()) {
    "ASIA/SHANGHAI", "CHINA STANDARD TIME", "GMT+08:00" -> beijing
    "UTC", "ETC/UTC", "GMT" -> ZoneOffset.UTC
    else -> throw IllegalArgumentException("ICS 时区暂不支持，请导出北京时间或 UTC 课表。")
}

private fun dateTime(value: String, defaultZone: ZoneId): LocalDateTime {
    val local = runCatching { LocalDateTime.parse(value.removeSuffix("Z"), timestamp) }.getOrNull()
    require(local != null) { "请使用包含开始和结束时间的 ICS 课程，暂不支持全天事件或此日期格式。" }
    val from = if (value.endsWith('Z')) ZoneOffset.UTC else defaultZone
    return local.atZone(from).withZoneSameInstant(beijing).toLocalDateTime()
}

private fun plain(value: String): String = Regex("""\\(.)""").replace(value) {
    when (val char = it.groupValues[1]) { "N", "n" -> " "; else -> char }
}.replace(Regex("""\p{Cc}"""), " ").trim()

private class CourseEvent {
    val fields = mutableMapOf<String, String>()
    var start: LocalDateTime? = null
    var end: LocalDateTime? = null
    val excluded = hashSetOf<LocalDateTime>()

    fun add(key: String, params: String, value: String, fallback: ZoneId) {
        when (key) {
            "RECURRENCE-ID", "RDATE", "EXRULE" -> throw IllegalArgumentException(badRule)
            "DTSTART", "DTEND", "EXDATE" -> {
                var tz = fallback
                for (param in params.split(';')) {
                    if (param.startsWith("TZID=", true)) tz = zone(param.substringAfter('='))
                }
                if (key == "EXDATE") {
                    value.splitToSequence(',').forEach { excluded += dateTime(it, tz) }
                } else {
                    require(fields.put(key, value) == null) { badCalendar }
                    if (key == "DTSTART") start = dateTime(value, tz) else end = dateTime(value, tz)
                }
            }
            "UID", "SUMMARY", "LOCATION", "DESCRIPTION", "STATUS", "RRULE" -> {
                require(!params.contains("ENCODING=", true)) { "请导出 UTF-8 文本格式的 ICS 课表。" }
                require(fields.put(key, value) == null) { badCalendar }
            }
        }
    }

    fun lessons(first: LocalDate, weeks: Int, output: MutableSet<Lesson>) {
        if (fields["STATUS"].equals("CANCELLED", true)) return
        val begin = requireNotNull(start) { "ICS 课程缺少开始时间。" }
        val finish = requireNotNull(end) { "ICS 课程缺少结束时间，请使用含 DTEND 的日历文件。" }
        require(begin.toLocalDate() == finish.toLocalDate() && begin < finish && begin.second == 0 && finish.second == 0) {
            "ICS 课程需在同一天内起止，时间精确到分钟。"
        }
        val title = plain(fields["SUMMARY"].orEmpty())
        val place = plain(fields["LOCATION"].orEmpty())
        val teacher = if (fields["UID"].orEmpty().endsWith("@meeting-notes.local")) {
            plain(fields["DESCRIPTION"].orEmpty()).substringAfter(" · ", "")
        } else ""
        require(title.isNotBlank() && maxOf(title.length, place.length, teacher.length) <= 512) {
            "请检查 ICS 课程名称是否为空，课程、教室和教师均不能超过 512 字。"
        }
        // Restrict weekly repeats to a single weekday matching DTSTART. Keep COUNT relative
        // to the original event even when the requested semester starts later.
        var count = 1
        var interval = 1
        var until = LocalDateTime.MAX
        fields["RRULE"]?.let { text ->
            val rules = mutableMapOf<String, String>()
            for (item in text.uppercase().splitToSequence(';')) {
                val key = item.substringBefore('=')
                require(key in setOf("FREQ", "COUNT", "INTERVAL", "UNTIL", "BYDAY", "WKST") &&
                    rules.put(key, item.substringAfter('=')) == null) { badRule }
            }
            require(rules["FREQ"] == "WEEKLY" && !("COUNT" in rules && "UNTIL" in rules)) { badRule }
            rules["BYDAY"]?.let { require(it == begin.dayOfWeek.name.take(2)) { badRule } }
            count = (rules["COUNT"] ?: Int.MAX_VALUE.toString()).toIntOrNull() ?: 0
            interval = (rules["INTERVAL"] ?: "1").toIntOrNull() ?: 0
            require(count > 0 && interval in 1..53) { badRule }
            rules["UNTIL"]?.let { until = dateTime(it, beijing) }
        }
        val last = first.plusWeeks(weeks.toLong())
        val lead = ChronoUnit.DAYS.between(begin.toLocalDate(), first).coerceAtLeast(0)
        var i = (lead + interval * 7 - 1) / (interval * 7)
        while (i < count) {
            val occurrence = begin.plusWeeks(i++ * interval)
            val day = occurrence.toLocalDate()
            if (day >= last || occurrence > until) break
            if (occurrence in excluded) continue
            val week = ChronoUnit.WEEKS.between(first, day).toInt() + 1
            output += Lesson(title, day.toString(), begin.toLocalTime().toString(), finish.toLocalTime().toString(), place, teacher, week)
            require(output.size <= 5000) { "课程超过 5000 次，请缩小导入范围。" }
        }
    }
}

internal fun parseAcademicIcs(text: String, first: LocalDate, weeks: Int): Semester {
    require(first.dayOfWeek == DayOfWeek.MONDAY && first.toString().length == 10 && weeks in 1..53) {
        "请填写首周周一和 1 至 53 周的学期长度。"
    }
    require(text.length <= 2 * 1024 * 1024) { "ICS 文件过大。" }
    val stack = mutableListOf<String>()
    val rows = linkedSetOf<Lesson>()
    var finished = false
    var fallback = beijing
    var event: CourseEvent? = null
    var events = 0
    val unfolded = text.removePrefix("\uFEFF").replace(Regex("""(?:\r\n|[\n\r])[ \t]"""), "")
    for (line in unfolded.lineSequence()) {
        if (line.isBlank()) continue
        require(!finished && ':' in line) { badCalendar }
        val header = line.substringBefore(':')
        val key = header.substringBefore(';').uppercase()
        val value = line.substringAfter(':')
        when (key) {
            "BEGIN" -> {
                val part = value.uppercase()
                require(stack.size < 8 && (stack.isEmpty() == (part == "VCALENDAR"))) { badCalendar }
                if (part == "VEVENT") {
                    require(stack.size == 1 && ++events <= 5000) { "请使用最多包含 5000 个日程的 ICS 文件。" }
                    event = CourseEvent()
                }
                stack += part
            }
            "END" -> {
                require(stack.isNotEmpty() && stack.removeAt(stack.lastIndex).equals(value, true)) { badCalendar }
                if (value.equals("VEVENT", true)) {
                    requireNotNull(event) { badCalendar }.lessons(first, weeks, rows)
                    event = null
                }
                finished = stack.isEmpty()
            }
            else -> when (stack.lastOrNull()) {
                null -> throw IllegalArgumentException(badCalendar)
                "VCALENDAR" -> when (key) {
                    "X-WR-TIMEZONE" -> fallback = zone(value)
                    "METHOD" -> require(!value.equals("CANCEL", true)) { "取消通知不能作为课表导入。" }
                }
                "VEVENT" -> event?.add(key, header.substringAfter(';', ""), value, fallback)
            }
        }
    }
    require(finished) { badCalendar }
    require(rows.isNotEmpty()) { "所选学期未找到课程，请核对首周周一和教学周数。" }
    return Semester(1, first.toString(), weeks, rows.sortedWith(compareBy({ it.date }, { it.start }, { it.title })))
}
