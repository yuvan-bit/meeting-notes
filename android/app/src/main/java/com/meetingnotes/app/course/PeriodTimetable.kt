package com.meetingnotes.app.course

/** One equally tall row. A null period marks an observed time window without a school number. */
internal data class PeriodTimetableSlot(
    val label: String,
    val start: String,
    val end: String,
    val period: Int?,
)

/**
 * A display group. Original lessons and their actual times remain available for details and editing.
 * Every block uses the full day-column width. conflictCount counts other blocks whose row ranges
 * intersect this block, including courses sharing a coarse inferred row without a real-time overlap.
 */
internal data class PeriodTimetableBlock(
    val lessons: List<Lesson>,
    val startRow: Int,
    val endRowExclusive: Int,
    val conflictCount: Int = 0,
) {
    val title: String get() = lessons.first().title
    val location: String get() = lessons.first().location
    val teacher: String get() = lessons.first().teacher
    val date: String get() = lessons.first().date
    val hasClockTime: Boolean get() = lessons.isNotEmpty() && lessons.all { it.hasClockTime }
    val start: String get() = if (hasClockTime) lessons.minOf { it.start } else ""
    val end: String get() = if (hasClockTime) lessons.maxOf { it.end } else ""
    val rowSpan: Int get() = endRowExclusive - startRow
}

internal data class PeriodTimetableGrid(
    val slots: List<PeriodTimetableSlot>,
    val days: Map<String, List<PeriodTimetableBlock>>,
    val usesSchoolPeriods: Boolean,
)

/** A live clock marker is meaningful only when every displayed row has a real ordered range. */
internal val PeriodTimetableGrid.hasCompleteClockAxis: Boolean get() = slots.isNotEmpty() &&
    slots.all { it.start.isNotEmpty() && it.end.isNotEmpty() && it.start < it.end } &&
    slots.zipWithNext().all { (first, next) -> first.end <= next.start }

/** Connected row overlaps occupy one full-width card and expose all alternatives in its details. */
internal data class PeriodTimetableGroup(
    val blocks: List<PeriodTimetableBlock>,
    val startRow: Int,
    val endRowExclusive: Int,
) {
    val rowSpan: Int get() = endRowExclusive - startRow
}

/** Call with one day's blocks. Back-to-back blocks retain their own cards. */
internal fun groupPeriodBlocks(blocks: List<PeriodTimetableBlock>): List<PeriodTimetableGroup> {
    val ordered = blocks.sortedWith(
        compareBy({ it.startRow }, { it.endRowExclusive }, { it.title }, { it.location }, { it.teacher }),
    )
    val groups = mutableListOf<PeriodTimetableGroup>()
    for (block in ordered) {
        val previous = groups.lastOrNull()
        if (previous == null || block.startRow >= previous.endRowExclusive) {
            groups += PeriodTimetableGroup(listOf(block), block.startRow, block.endRowExclusive)
        } else {
            groups[groups.lastIndex] = previous.copy(
                blocks = previous.blocks + block,
                endRowExclusive = maxOf(previous.endRowExclusive, block.endRowExclusive),
            )
        }
    }
    return groups
}

private data class PeriodWindow(val start: Int, val end: Int)
private data class IndexedPeriodWindow(val window: PeriodWindow, val period: Int?)
private data class PeriodLesson(val lesson: Lesson, val window: PeriodWindow)
private data class CourseIdentity(val date: String, val title: String, val location: String, val teacher: String)

// Separates an ordinary classroom break from lunch or an evening break. It does not create times.
private const val MAX_CONTINUOUS_BREAK_MINUTES = 30
private const val MAX_INFERRED_ROWS = 24

/**
 * Builds one common axis for the whole semester, so changing weeks never moves its teaching rows.
 * Imported school periods take precedence. Legacy files use observed start/end boundaries, with
 * ordinary uncovered breaks removed. If timings are too irregular, an hourly axis bounds the row
 * count without pretending to know the school's period numbers.
 */
internal fun buildPeriodTimetable(semester: Semester): PeriodTimetableGrid {
    if (semester.rows.any { it.periodStart != null }) return buildNumberedTimetable(semester)
    val timed = semester.rows.map { it.resolvedFor(semester.periods) }.filter { it.hasClockTime }
        .map { PeriodLesson(it, periodWindow(it.start, it.end)) }
    val indexed = if (semester.periods.isNotEmpty()) {
        schoolWindows(semester.periods, timed)
    } else {
        inferWindows(timed.map { it.window }).map { IndexedPeriodWindow(it, null) }
    }
    val slots = indexed.mapIndexed { index, item ->
        PeriodTimetableSlot(
            label = item.period?.toString() ?: if (semester.periods.isEmpty()) (index + 1).toString() else "—",
            start = item.window.start.periodClock(),
            end = item.window.end.periodClock(),
            period = item.period,
        )
    }
    val blocks = timed.groupBy { item ->
        val lesson = item.lesson
        CourseIdentity(lesson.date, lesson.title, lesson.location, lesson.teacher)
    }.values.flatMap { courses ->
        mergeContinuousCourses(courses, indexed)
    }
    return PeriodTimetableGrid(slots, withPeriodConflicts(blocks), semester.periods.isNotEmpty())
}

private fun withPeriodConflicts(blocks: List<PeriodTimetableBlock>): Map<String, List<PeriodTimetableBlock>> =
    blocks.groupBy { it.date }.toSortedMap().mapValues { (_, day) ->
        val starts = day.map { it.startRow }.sorted()
        val ends = day.map { it.endRowExclusive }.sorted()
        day.map { block ->
            block.copy(conflictCount =
                starts.countBefore(block.endRowExclusive) - ends.countBefore(block.startRow + 1) - 1,
            )
        }.sortedWith(compareBy({ it.startRow }, { it.endRowExclusive }, { it.title }, { it.location }, { it.teacher }))
    }

private data class PositionedCourse(val lesson: Lesson, val first: Int, val last: Int)

/** Keeps real period numbers even when the school has supplied no clock timetable. */
private fun buildNumberedTimetable(semester: Semester): PeriodTimetableGrid {
    val rows = semester.rows.map { it.resolvedFor(semester.periods) }
    val count = maxOf(semester.periods.size, rows.maxOfOrNull { it.periodEnd ?: 0 } ?: 0)
    val starts = List(count) { linkedSetOf<String>() }
    val ends = List(count) { linkedSetOf<String>() }
    rows.filter { it.hasClockTime && it.periodStart != null }.forEach { lesson ->
        // A two-period lesson only proves its first start and last end. Its internal
        // teaching/break boundaries cannot be reconstructed from the total duration.
        starts[lesson.periodStart!! - 1] += lesson.start
        ends[lesson.periodEnd!! - 1] += lesson.end
    }
    val numbered = (1..count).map { number ->
        val school = semester.periods.getOrNull(number - 1)
        val from = school?.start ?: starts[number - 1].singleOrNull().orEmpty()
        val until = school?.end ?: ends[number - 1].singleOrNull().orEmpty()
        val inconsistent = from.isNotEmpty() && until.isNotEmpty() && from >= until
        PeriodTimetableSlot(number.toString(), if (inconsistent) "" else from,
            if (inconsistent) "" else until, number)
    }
    val extraCourses = mutableListOf<Lesson>()
    val positioned = mutableListOf<PositionedCourse>()
    rows.forEach { lesson ->
        if (lesson.periodStart != null && lesson.periodEnd != null) {
            positioned += PositionedCourse(lesson, lesson.periodStart!! - 1, lesson.periodEnd!!)
        } else if (lesson.hasClockTime) {
            val window = periodWindow(lesson.start, lesson.end)
            val covered = numbered.indices.filter { index ->
                val slot = numbered[index]
                slot.start.isNotEmpty() && slot.end.isNotEmpty() &&
                    periodWindow(slot.start, slot.end).overlaps(window)
            }
            if (covered.isNotEmpty() && window.start >= periodMinute(numbered[covered.first()].start) &&
                window.end <= periodMinute(numbered[covered.last()].end)) {
                positioned += PositionedCourse(lesson, covered.first(), covered.last() + 1)
            } else extraCourses += lesson
        }
    }
    // A clock-only activity whose relation to the unknown school timetable cannot be proved
    // keeps an explicit unnumbered row. It is never dropped or assigned a guessed period.
    val extraWindows = inferWindows(extraCourses.map { periodWindow(it.start, it.end) })
    val extras = extraWindows.mapIndexed { index, window ->
        PeriodTimetableSlot("时段${index + 1}", window.start.periodClock(), window.end.periodClock(), null)
    }
    extraCourses.forEach { lesson ->
        val window = periodWindow(lesson.start, lesson.end)
        val first = extraWindows.indexOfFirst { it.overlaps(window) }
        val last = extraWindows.indexOfLast { it.overlaps(window) }
        check(first >= 0 && last >= first) { "课程缺少可显示的时段" }
        positioned += PositionedCourse(lesson, count + first, count + last + 1)
    }
    val slots = numbered + extras
    val blocks = positioned.groupBy { item ->
        val lesson = item.lesson
        CourseIdentity(lesson.date, lesson.title, lesson.location, lesson.teacher)
    }.values.flatMap { courses -> mergeNumberedCourses(courses, slots) }
    return PeriodTimetableGrid(slots, withPeriodConflicts(blocks), true)
}

private fun mergeNumberedCourses(
    courses: List<PositionedCourse>,
    slots: List<PeriodTimetableSlot>,
): List<PeriodTimetableBlock> {
    val ordered = courses.sortedWith(compareBy({ it.first }, { it.last }, { it.lesson.start }, { it.lesson.end }))
    val blocks = mutableListOf<PeriodTimetableBlock>()
    for (course in ordered) {
        val previous = blocks.lastOrNull()
        val previousEnd = previous?.let { if (it.hasClockTime) it.end else slots[it.endRowExclusive - 1].end }.orEmpty()
        val nextStart = if (course.lesson.hasClockTime) course.lesson.start else slots[course.first].start
        val knownLongBreak = previousEnd.isNotEmpty() && nextStart.isNotEmpty() &&
            periodMinute(nextStart) - periodMinute(previousEnd) > MAX_CONTINUOUS_BREAK_MINUTES
        val sameAxis = previous == null || (slots[previous.endRowExclusive - 1].period != null) ==
            (slots[course.first].period != null)
        if (previous != null && course.first <= previous.endRowExclusive && !knownLongBreak && sameAxis) {
            blocks[blocks.lastIndex] = previous.copy(lessons = previous.lessons + course.lesson,
                endRowExclusive = maxOf(previous.endRowExclusive, course.last))
        } else blocks += PeriodTimetableBlock(listOf(course.lesson), course.first, course.last)
    }
    return blocks
}

private fun schoolWindows(periods: List<SchoolPeriod>, lessons: List<PeriodLesson>): List<IndexedPeriodWindow> {
    val school = periods.mapIndexed { index, period ->
        IndexedPeriodWindow(periodWindow(period.start, period.end), index + 1)
    }
    require(school.zipWithNext().all { (first, next) -> first.window.end <= next.window.start }) {
        "学校作息不能重叠或倒序"
    }
    // A special lesson outside the supplied school timetable still needs a visible row. Do not
    // turn the breaks inside a normal multi-period lesson into extra rows.
    val extras = lessons.flatMap { course ->
        val covered = school.filter { it.window.overlaps(course.window) }
        if (covered.isEmpty()) {
            listOf(course.window)
        } else {
            buildList {
                if (course.window.start < covered.first().window.start) {
                    add(PeriodWindow(course.window.start, covered.first().window.start))
                }
                if (course.window.end > covered.last().window.end) {
                    add(PeriodWindow(covered.last().window.end, course.window.end))
                }
            }
        }
    }
    // Infer each uncovered gap separately, so a fallback row cannot cross a school period.
    val bounds = listOf(0) + school.flatMap { listOf(it.window.start, it.window.end) } + listOf(24 * 60)
    val additional = bounds.zipWithNext().flatMap { (start, end) ->
        if (school.any { it.window.start <= start && it.window.end >= end }) {
            emptyList()
        } else {
            inferWindows(extras.mapNotNull { extra ->
                val from = maxOf(start, extra.start)
                val until = minOf(end, extra.end)
                if (from < until) PeriodWindow(from, until) else null
            }).map { IndexedPeriodWindow(it, null) }
        }
    }
    return (school + additional).sortedBy { it.window.start }
}

private fun inferWindows(input: List<PeriodWindow>): List<PeriodWindow> {
    if (input.isEmpty()) return emptyList()
    val windows = input.distinct()
    val starts = windows.map { it.start }.toSet()
    val ends = windows.map { it.end }.toSet()
    val boundaries = (starts + ends).sorted()
    val observed = boundaries.zipWithNext().mapNotNull { (start, end) ->
        // A combined 08:00–09:40 lesson must not turn the 08:45–08:55 break between
        // observed individual periods into a third teaching row.
        if ((start in starts || end in ends) && windows.any { it.start < end && start < it.end }) {
            PeriodWindow(start, end)
        } else null
    }
    if (observed.size <= MAX_INFERRED_ROWS) return observed
    val first = windows.minOf { it.start }
    val last = windows.maxOf { it.end }
    return (first / 60 until (last + 59) / 60).map { hour ->
        PeriodWindow(maxOf(first, hour * 60), minOf(last, (hour + 1) * 60))
    }.filter { slot -> windows.any { it.overlaps(slot) } }
}

private fun mergeContinuousCourses(
    courses: List<PeriodLesson>,
    slots: List<IndexedPeriodWindow>,
): List<PeriodTimetableBlock> {
    val ordered = courses.sortedWith(compareBy({ it.window.start }, { it.window.end }))
    val blocks = mutableListOf<PeriodTimetableBlock>()
    for (course in ordered) {
        val start = slots.indexOfFirst { it.window.overlaps(course.window) }
        val last = slots.indexOfLast { it.window.overlaps(course.window) }
        check(start >= 0 && last >= start) { "课程缺少可显示的时间行" }
        val previous = blocks.lastOrNull()
        if (previous != null && start <= previous.endRowExclusive &&
            course.window.start - periodMinute(previous.end) <= MAX_CONTINUOUS_BREAK_MINUTES
        ) {
            blocks[blocks.lastIndex] = previous.copy(
                lessons = previous.lessons + course.lesson,
                endRowExclusive = maxOf(previous.endRowExclusive, last + 1),
            )
        } else {
            blocks += PeriodTimetableBlock(listOf(course.lesson), start, last + 1)
        }
    }
    return blocks
}

private fun List<Int>.countBefore(value: Int): Int {
    var from = 0
    var until = size
    while (from < until) {
        val middle = (from + until) / 2
        if (this[middle] < value) from = middle + 1 else until = middle
    }
    return from
}

private fun PeriodWindow.overlaps(other: PeriodWindow): Boolean = start < other.end && other.start < end

private fun periodWindow(start: String, end: String): PeriodWindow {
    val from = periodMinute(start)
    val until = periodMinute(end)
    require(from < until) { "课程结束时间必须晚于开始时间" }
    return PeriodWindow(from, until)
}

private val periodClockPattern = Regex("([01][0-9]|2[0-3]):[0-5][0-9]")

private fun periodMinute(value: String): Int {
    require(periodClockPattern.matches(value)) { "课程时间必须使用 HH:mm 格式" }
    return value.substring(0, 2).toInt() * 60 + value.substring(3, 5).toInt()
}

private fun Int.periodClock(): String = "%02d:%02d".format(java.util.Locale.ROOT, this / 60, this % 60)
