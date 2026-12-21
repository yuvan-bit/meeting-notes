package com.meetingnotes.app.course

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
internal data class KingosoftCell(
    val day: Int,
    val section: String = "",
    val text: String = "",
    val title: String = "",
)

@Serializable
internal data class KingosoftSnapshot(
    val state: String = "empty",
    val cells: List<KingosoftCell> = emptyList(),
    val skipped: Int = 0,
    val truncated: Boolean = false,
    val errorPhase: String = "",
    val errorName: String = "",
)

private val kingosoftJson = Json { ignoreUnknownKeys = true }
private val dayNames = listOf("周一", "周二", "周三", "周四", "周五", "周六", "周日")
private const val FORMAT_HINT = "学校页面返回的课表格式无法识别，请刷新后重试，或改用截图/文件导入。"
private const val SCRIPT_HINT = "读取当前页面时出现异常，请刷新后重试，或改用截图/文件导入。"
private const val EMPTY_HINT = "当前页面未找到课程表。请确认学生已登录并进入“教学安排 → 学期课表”，等课表显示后再点“读取当前课表”。"

private val weekToken =
    "(?:第?[0-9]{1,2}(?:\\s*[-~至—–－]\\s*[0-9]{1,2})?(?:\\s*周)?(?:\\s*[(（]?\\s*[单双]\\s*周?\\s*[)）]?)?)"
private val kingosoftMarker = Regex(
    "($weekToken(?:\\s*[,，、]\\s*$weekToken)*)\\s*周?\\s*[\\[【]\\s*第?\\s*([0-9]{1,2})(?:\\s*[-~至—–－]\\s*([0-9]{1,2}))?\\s*节?\\s*[\\]】]\\s*节?",
)
private val kingosoftBracketFirstMarker = Regex(
    "[\\[【]\\s*($weekToken(?:\\s*[,，、]\\s*$weekToken)*)\\s*周?\\s*[\\]】]\\s*节?\\s*第?\\s*([0-9]{1,2})(?:\\s*[-~至—–－]\\s*([0-9]{1,2}))?\\s*节?",
)
private val sectionPattern = Regex("^([0-9]{1,2})(?:[-~至—–－]([0-9]{1,2}))?$")
private val weekRangePattern = Regex("^([0-9]{1,2})(?:[-~至—–－]([0-9]{1,2}))?$")
private val weekParityBracket = Regex("^(.+?)[(（]([单双])[)）]$")
private val weekParitySuffix = Regex("^(.+?)([单双])$")

internal fun decodeKingosoftSnapshot(raw: String?): KingosoftSnapshot {
    require(!raw.isNullOrBlank() && raw != "null") { "学校页面未返回课表，请等待课表加载完成后重试。" }
    require(raw.length <= 512 * 1024) { FORMAT_HINT }
    val snapshot = try {
        kingosoftJson.decodeFromString<KingosoftSnapshot>(raw)
    } catch (_: Exception) {
        throw IllegalArgumentException(FORMAT_HINT)
    }
    require(snapshot.state in setOf("ready", "empty", "script_error")) { FORMAT_HINT }
    if (snapshot.state == "script_error") throw IllegalArgumentException(SCRIPT_HINT)
    require(snapshot.cells.size <= 400) { "课表内容过长，请改用截图或文件导入。" }
    require(snapshot.cells.all { cell ->
        cell.day in 1..7 && cell.section.length <= 8 && cell.text.length <= 8192 && cell.title.length <= 1024
    }) { FORMAT_HINT }
    return snapshot
}

/** Expands 青果 week specs such as `1-16`, `1-8,10-16` or `1-8(单)` to the standard CSV week format. */
internal fun normalizeKingosoftWeeks(raw: String): String? {
    val tokens = raw.trim().split(',', '，', '、').map { it.trim() }.filter { it.isNotEmpty() }
    if (tokens.isEmpty()) return null
    val normalized = tokens.map { token ->
        var text = token.replace("第", "").replace("周", "").replace(" ", "")
            .replace('（', '(').replace('）', ')')
        var parity = ""
        weekParityBracket.matchEntire(text)?.let { parity = it.groupValues[2]; text = it.groupValues[1] }
        if (parity.isEmpty()) weekParitySuffix.matchEntire(text)?.let { parity = it.groupValues[2]; text = it.groupValues[1] }
        val match = weekRangePattern.matchEntire(text) ?: return null
        val start = match.groupValues[1].toInt()
        val end = match.groupValues[2].toIntOrNull() ?: start
        if (start !in 1..60 || end !in start..60) return null
        val range = if (start == end) "$start" else "$start-$end"
        if (parity.isEmpty()) range else "$range${parity}周"
    }
    return normalized.joinToString(",")
}

private data class KingosoftMarker(
    val lineIndex: Int,
    val weeks: String,
    val sectionStart: Int,
    val sectionEnd: Int,
    val prefix: String,
    val suffix: String,
)

private fun findMarker(line: String, index: Int): KingosoftMarker? {
    val match = kingosoftMarker.find(line) ?: kingosoftBracketFirstMarker.find(line) ?: return null
    val weeks = normalizeKingosoftWeeks(match.groupValues[1]) ?: return null
    val start = match.groupValues[2].toInt()
    val end = match.groupValues[3].toIntOrNull() ?: start
    if (start !in 1..30 || end !in start..30) return null
    val prefix = line.substring(0, match.range.first).trim().trim('·', '•', '-', '—')
    val suffix = line.substring(match.range.last + 1).trim().trim('·', '•', '-', '—')
    return KingosoftMarker(index, weeks, start, end, prefix, suffix)
}

private fun cleanField(value: String, limit: Int): String =
    value.replace(Regex("[\\u0000-\\u001f\\u007f]"), " ").replace(Regex("\\s+"), " ").trim().take(limit)

private fun parseCell(cell: KingosoftCell, day: String): List<List<String>> {
    val lines = cell.text.replace("\r\n", "\n").replace('\r', '\n').lines()
        .map { it.trim() }.filter { it.isNotEmpty() }
    val markers = lines.mapIndexedNotNull { index, line -> findMarker(line, index) }
    if (markers.isNotEmpty()) return parseLines(lines, markers, day)
    // Some grids put structured data in a hover title instead of the cell text.
    if (cell.title.isNotBlank()) {
        val titleLines = cell.title.replace("\r\n", "\n").replace('\r', '\n').lines()
            .map { it.trim() }.filter { it.isNotEmpty() }
        val titleMarkers = titleLines.mapIndexedNotNull { index, line -> findMarker(line, index) }
        if (titleMarkers.isNotEmpty()) return parseLines(titleLines, titleMarkers, day)
    }
    return emptyList()
}

private fun parseLines(lines: List<String>, markers: List<KingosoftMarker>, day: String): List<List<String>> {
    val rows = mutableListOf<List<String>>()
    markers.forEachIndexed { markerIndex, marker ->
        val nextLineIndex = markers.getOrNull(markerIndex + 1)?.lineIndex
        val trailing = lines.subList(marker.lineIndex + 1, nextLineIndex ?: lines.size)
        val previousMarker = markers.getOrNull(markerIndex - 1)
        val before = if (previousMarker == null) {
            lines.subList(0, marker.lineIndex)
        } else {
            val previousTrailing = lines.subList(previousMarker.lineIndex + 1, marker.lineIndex)
            val previousLocationCount = if (previousTrailing.size > 2) previousTrailing.size - 2 else 0
            previousTrailing.drop(previousLocationCount)
        }
        val nameLines = before.takeLast(2)
        var name = cleanField(when {
            nameLines.size >= 2 -> nameLines[0]
            nameLines.size == 1 -> nameLines[0]
            else -> ""
        }, 200)
        var teacher = cleanField(if (nameLines.size >= 2) nameLines[1] else "", 64)
        if (name.isEmpty() && marker.prefix.isNotEmpty()) {
            val inline = marker.prefix.split(Regex("\\s+")).filter(String::isNotEmpty)
            if (inline.size >= 2) {
                name = cleanField(inline.dropLast(1).joinToString(" "), 200)
                if (teacher.isEmpty()) teacher = cleanField(inline.last(), 64)
            } else {
                name = cleanField(marker.prefix, 200)
            }
        }
        val locationLines = when {
            nextLineIndex == null -> trailing
            trailing.size > 2 -> trailing.dropLast(2)
            else -> emptyList()
        }
        var location = cleanField(locationLines.joinToString(" "), 128)
        if (location.isEmpty()) location = cleanField(marker.suffix, 128)
        if (name.isEmpty()) return@forEachIndexed
        val section = if (marker.sectionStart == marker.sectionEnd) "${marker.sectionStart}" else "${marker.sectionStart}-${marker.sectionEnd}"
        rows.add(listOf(name, day, marker.weeks, section, location, teacher))
    }
    return rows
}

internal fun parseKingosoftSnapshot(raw: String?): AcademicScreenshotTable {
    val snapshot = decodeKingosoftSnapshot(raw)
    if (snapshot.state == "empty" || snapshot.cells.isEmpty()) throw IllegalArgumentException(EMPTY_HINT)
    val warnings = linkedSetOf<String>()
    val rows = linkedSetOf<List<String>>()
    var skippedCells = 0
    var skippedNames = 0
    var skippedWeeks = 0
    var skippedSections = 0
    for (cell in snapshot.cells) {
        val day = dayNames.getOrNull(cell.day - 1) ?: continue
        if (cell.text.isBlank() && cell.title.isBlank()) continue
        val parsed = parseCell(cell, day)
        if (parsed.isEmpty()) {
            val hasMarker = cell.text.contains('[') || cell.text.contains('【') || cell.title.contains('[') || cell.title.contains('【')
            if (hasMarker) skippedWeeks++ else skippedCells++
            continue
        }
        rows.addAll(parsed)
    }
    val deduped = rows.toList()
    val normalized = deduped.mapNotNull { row ->
        val name = row[0]
        if (name.isBlank()) { skippedNames++; return@mapNotNull null }
        val weeks = row[2].ifBlank { skippedWeeks++; return@mapNotNull null }
        val section = row[3]
        if (!validSection(section)) { skippedSections++; return@mapNotNull null }
        row
    }.distinct()
    if (normalized.isEmpty()) {
        throw IllegalArgumentException("未识别到可导入的课程周次。请确认当前是整学期“学期课表”并等待加载完成后重试，或改用截图/文件导入。")
    }
    val skipped = maxOf(snapshot.skipped, skippedCells)
    if (skipped > 0) warnings.add("有 $skipped 个课表格子未识别到周次，已跳过，请核对。")
    if (skippedNames > 0) warnings.add("有 $skippedNames 条课程未识别到课程名，已跳过，请核对。")
    if (skippedWeeks > 0) warnings.add("有 $skippedWeeks 条课程周次无法识别，已跳过，请核对。")
    if (skippedSections > 0) warnings.add("有 $skippedSections 条课程节次无法识别，已跳过，请核对。")
    if (snapshot.truncated) warnings.add("课表格子较多，仅读取前 400 个格子，请核对该学期课表是否完整。")
    if (normalized.count { it[4].isBlank() } > 0) warnings.add("部分课程缺少地点，请核对。")
    if (normalized.count { it[5].isBlank() } > 0) warnings.add("部分课程缺少教师，请核对。")
    return AcademicScreenshotTable(academicCsv(normalized), warnings.toList())
}

private fun validSection(section: String): Boolean {
    val match = sectionPattern.matchEntire(section) ?: return false
    val start = match.groupValues[1].toInt()
    val end = match.groupValues[2].toIntOrNull() ?: start
    return start in 1..30 && end in start..30
}
