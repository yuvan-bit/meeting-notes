package com.meetingnotes.app.course

import java.text.Normalizer

internal data class AcademicScreenshotTable(val csv: String, val warnings: List<String>)

private val weekLabel = Regex("周数|周次|教学周")
private val separators = Regex("[~至—–－]")
private val specPart = Regex("第?([0-9]{1,2}(?:-[0-9]{1,2})?)周?(?:[(]?([单双])周?[)]?周?)?")
private val metadata = Regex("周数|周次|教学周|校区|地点|教室|教师|老师|教学班|考核|组成|备注|班组|上课时间|上课时段|课程时间|起止时间")
private val classTitle = Regex("教学班[:]?([^:☆●]{1,90}?)-[0-9]{3,}")
private val roomLabel = Regex("(?:上课)?(?:地点|教室):?")
private val teacherLabel = Regex("(?:任课|授课)?(?:教师|老师):?")
private val endField = Regex("教学班|考核方式|选课备注|校区|周数|周次|教学周|上课时间|上课时段|课程时间|起止时间|时间:|[☆★■●◆※]")
private val cellClock = Regex("(?:[01]?[0-9]|2[0-3]):[0-5][0-9]")
private val courseClockLabel = Regex("^(?:上课时间|上课时段|课程时间|起止时间|时间):?")
private val labeledClockRange = Regex("(?:上课时间|上课时段|课程时间|起止时间|^时间):?((?:[01]?[0-9]|2[0-3]):[0-5][0-9])[-~至—–－]((?:[01]?[0-9]|2[0-3]):[0-5][0-9])(?![0-9:])")
private val noise = Regex("[\\s\\u00a0\\u200b\\uE000-\\uF8FF]+")
internal fun compactCell(value: String) = Normalizer.normalize(value, Normalizer.Form.NFKC).replace(noise, "")

internal fun courseWeeks(value: String): String? {
    val text = compactCell(value)
    val label = weekLabel.find(text) ?: return null
    val spec = separators.replace(text.substring(label.range.last + 1).trimStart(':')
        .substringBefore("校区").substringBefore("地点").substringBefore("上课").substringBefore("教师")
        .substringBefore("课程时间").substringBefore("起止时间").substringBefore("时间:")
        .trimEnd('●','·','☆','★','■','◆'), "-")
    val parts = spec.split(',', '、', '/', ';')
    return parts.joinToString(",") { token ->
        val m = specPart.matchEntire(token)
        if (m == null) "?" else m.groupValues[1] + m.groupValues[2].let { if (it.isEmpty()) "" else it + "周" }
    }.takeIf { '?' !in it }
}

internal fun academicCsv(rows: List<List<String>>): String = buildString {
    val withClocks = rows.any { it.size >= 8 && (it[6].isNotBlank() || it[7].isNotBlank()) }
    appendLine("课程,星期,周次,节次,地点,教师" + if (withClocks) ",开始,结束" else "")
    val columns = if (withClocks) 8 else 6
    for (row in rows) appendLine((0 until columns).joinToString(",") { column ->
        "\"" + row.getOrElse(column) { "" }.replace("\"", "\"\"") + "\""
    })
}

private fun portalClockRange(start: String, end: String): Pair<String, String>? {
    if (!cellClock.matches(start) || !cellClock.matches(end)) return null
    val normalized = start.padStart(5, '0') to end.padStart(5, '0')
    return normalized.takeIf { it.first < it.second }
}

/** Both the school list and the screenshot reader supply day, section and multi-line course details. */
internal fun parsePortalCells(cells: List<List<String>>, other: Boolean): AcademicScreenshotTable {
    val rows = mutableListOf<List<String>>()
    val warnings = linkedSetOf<String>()
    for (cell in cells) {
        val (rawDay, section, raw) = cell
        val rowClock = portalClockRange(cell.getOrElse(3) { "" }, cell.getOrElse(4) { "" })
        val day = rawDay.replace("星期", "周").replace('天', '日')
        val lines = raw.lines().map(::compactCell).filter(String::isNotEmpty)
        val starts = lines.indices.filter { weekLabel.containsMatchIn(lines[it]) }
        if (starts.isEmpty()) warnings.add("$day 第 "+section+" 节未读到周次，请补录。")
        val titleLines = starts.mapIndexed { index, start ->
            val previous = starts.getOrNull(index - 1) ?: -1
            var candidate = start - 1
            while (candidate > previous && courseClockLabel.containsMatchIn(lines[candidate])) candidate--
            candidate.takeIf { it > previous }
        }
        val titles = starts.mapIndexed { index, start ->
            val inline = lines[start].substringBefore(weekLabel.find(lines[start])!!.value).trim('·','●','☆',':')
            val before = titleLines[index]?.let(lines::get).orEmpty()
            when {
                inline.length >= 2 && !metadata.containsMatchIn(inline) -> inline
                index == 0 && start > 0 -> lines.take(start).filterNot { courseClockLabel.containsMatchIn(it) }.joinToString("")
                before.length >= 2 && !metadata.containsMatchIn(before) && !before.contains(':') && !before.contains(Regex("[;☆●]")) -> before
                else -> ""
            }
        }
        starts.forEachIndexed { i, pos ->
            val next = starts.getOrNull(i+1) ?: lines.size
            val nextTitleLine = titleLines.getOrNull(i + 1)
            val end = if (nextTitleLine != null && titles[i+1] == lines[nextTitleLine]) nextTitleLine else next
            val details = lines.subList(pos, end).joinToString("")
            val clockEvidence = linkedSetOf<Pair<String, String>>()
            rowClock?.let(clockEvidence::add)
            val evidenceStart = if (i == 0) 0 else titleLines[i]?.takeIf { titles[i] == lines[it] } ?: pos
            for (line in lines.subList(evidenceStart, end)) for (match in labeledClockRange.findAll(line)) {
                portalClockRange(match.groupValues[1], match.groupValues[2])?.let(clockEvidence::add)
            }
            val clocks = clockEvidence.singleOrNull()
            val nameFromClass = classTitle.find(details)?.groupValues?.get(1)
            val title = titles[i].ifBlank { nameFromClass.orEmpty() }
            val weeks = courseWeeks(details) ?: courseWeeks(lines[pos]).orEmpty()
            val row = rows.size + 1
            if (clockEvidence.size > 1) warnings.add("第 $row 条有不同的上课时间，已保留节次，请核对钟点。")
            if (titles[i].isBlank()) warnings.add(if (title.isBlank()) "第 $row 条缺少课程名，请补全。" else "第 $row 条标题缺失，已用教学班名称补全，请核对。")
            if (weeks.isBlank()) warnings.add("第 $row 条周次不清，请补全。")
            fun field(pattern: Regex): String {
                val label = pattern.find(details) ?: return ""
                val rest = details.substring(label.range.last + 1)
                val limit = listOfNotNull(endField.find(rest), teacherLabel.find(rest), roomLabel.find(rest)).minOfOrNull { it.range.first } ?: rest.length
                return rest.take(limit).trim('·','•',':','|','*','◆','●','☆').take(128)
            }
            rows.add(listOf(title, day, weeks, section, field(roomLabel), field(teacherLabel),
                clocks?.first.orEmpty(), clocks?.second.orEmpty()))
        }
    }
    require(rows.isNotEmpty()) { "未识别到课程周次，请使用教务系统的整学期列表。" }
    if (other) warnings.add("另有其他课程未标明星期或节次，未自动排入。")
    if (rows.any { it[4].isBlank() }) warnings.add("部分课程缺少地点，请核对。")
    if (rows.any { it[5].isBlank() }) warnings.add("部分课程缺少教师，请核对。")
    return AcademicScreenshotTable(academicCsv(rows), warnings.toList())
}
