package com.meetingnotes.app.course

import java.nio.ByteBuffer
import java.nio.charset.Charset
import java.nio.charset.CharacterCodingException
import java.time.DayOfWeek
import java.time.LocalDate
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

private fun decodeTable(bytes: ByteArray): String {
    val formats = when (bytes.take(2)) {
        listOf(0xff.toByte(), 0xfe.toByte()), listOf(0xfe.toByte(), 0xff.toByte()) -> listOf("UTF-16")
        else -> listOf("UTF-8", "GB18030")
    }
    for (format in formats) {
        try {
            return Charset.forName(format).newDecoder().decode(ByteBuffer.wrap(bytes)).toString().removePrefix("\uFEFF").trim('\r', '\n', ' ')
        } catch (_: CharacterCodingException) { /* Try the other common export encoding. */ }
    }
    throw IllegalArgumentException("无法识别文字编码，请导出 UTF-8 格式的课表。")
}

internal fun importAcademic(bytes: ByteArray, monday: String, count: String, periods: String): Semester {
    require(bytes.isNotEmpty() && bytes.size <= 2 * 1024 * 1024) { "请选择非空且不超过 2 MiB 的课表。" }
    val first = runCatching { LocalDate.parse(monday.trim()) }.getOrNull()
    require(first != null && first.dayOfWeek == DayOfWeek.MONDAY && monday.trim().length == 10) {
        "请填写第一教学周的周一，例如 2026-09-07。"
    }
    val weeks = count.trim().toIntOrNull()
    require(weeks != null && weeks in 1..53) { "教学周数应为 1 至 53。" }
    val term = if (bytes.size >= 4 && bytes[0] == 80.toByte() && bytes[1] == 75.toByte()) {
        parseAcademicTable(readAcademicXlsx(bytes), first, weeks, periods)
    } else {
        require(bytes[0] != 0xd0.toByte() || bytes.getOrNull(1) != 0xcf.toByte()) { "旧版 XLS 暂不支持，请另存为 XLSX 或复制课程列表。" }
        val text = decodeTable(bytes)
        require(!text.startsWith('<') && !text.startsWith("http", ignoreCase = true) && !text.contains('\u0000')) {
            "请复制带表头的课程列表，或选择导出的课表文件。网页链接不能直接导入。"
        }
        if (text.startsWith("BEGIN:VCALENDAR", ignoreCase = true)) parseAcademicIcs(text, first, weeks)
        else parseAcademicTable(splitAcademicText(text), first, weeks, periods)
    }
    return try {
        Semester.read(Json.encodeToString(term).byteInputStream())
    } catch (_: Exception) {
        throw IllegalArgumentException("请核对课程日期和长度，展开后的课表最多 5000 次课、2 MiB。")
    }
}

internal fun Semester.previewNote(): String {
    val occupied = rows.map { it.week }.toSet()
    val clashWeek = rows.groupBy { it.date }.values.firstNotNullOfOrNull { sameDay ->
        val lessons = sameDay.map { it.resolvedFor(periods) }
        conflictingLessonIndexes(lessons).firstOrNull()?.let { lessons[it].week }
    }
    return buildString {
        append("有课 ").append(occupied.size).append(" 周，首末课在第 ").append(occupied.min()).append(" 至 ").append(occupied.max()).append(" 周。")
        if (weeks > 1 && occupied.size == 1) append("仅发现一周，请核对是否导出整学期。")
        if (clashWeek != null) append("第 ").append(clashWeek).append(" 周有时间重叠，请核对。")
    }
}
