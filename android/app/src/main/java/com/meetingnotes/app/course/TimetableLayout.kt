package com.meetingnotes.app.course

import java.util.PriorityQueue

/** A course's position in one calendar day. Minute values are measured from midnight. */
internal data class TimetablePlacement(
    val lesson: Lesson,
    val lane: Int,
    val laneCount: Int,
    val topMinute: Int,
    val durationMinutes: Int,
)

internal data class TimetableRange(val startMinute: Int, val endMinute: Int)

private data class TimedLesson(val lesson: Lesson, val start: Int, val end: Int)
private data class ActiveLane(val end: Int, val lane: Int)

/**
 * Places overlapping courses beside each other. Every connected overlap group shares a lane
 * count, so cards keep the same width throughout the group. A course that starts exactly when
 * another ends can reuse its lane. Input order never determines the course positions.
 */
internal fun layoutTimetableDay(lessons: List<Lesson>): List<TimetablePlacement> {
    if (lessons.isEmpty()) return emptyList()
    val ordered = lessons.map { it.timed() }.sortedWith(
        compareBy<TimedLesson>({ it.start }, { it.end }, { it.lesson.title },
            { it.lesson.location }, { it.lesson.teacher }, { it.lesson.date }, { it.lesson.week }),
    )
    val result = ArrayList<TimetablePlacement>(ordered.size)
    var groupStart = 0
    var furthestEnd = ordered.first().end
    for (index in 1..ordered.size) {
        if (index < ordered.size && ordered[index].start < furthestEnd) {
            furthestEnd = maxOf(furthestEnd, ordered[index].end)
            continue
        }
        placeOverlapGroup(ordered.subList(groupStart, index), result)
        if (index < ordered.size) {
            groupStart = index
            furthestEnd = ordered[index].end
        }
    }
    return result
}

/** Encloses real course times on an hourly axis. Empty weeks use an 08:00–20:00 axis. */
internal fun timetableRange(lessons: List<Lesson>): TimetableRange {
    if (lessons.isEmpty()) return TimetableRange(8 * 60, 20 * 60)
    val timed = lessons.map { it.timed() }
    val first = timed.minOf { it.start }
    val last = timed.maxOf { it.end }
    return TimetableRange(
        startMinute = first / 60 * 60,
        endMinute = ((last + 59) / 60 * 60).coerceAtMost(24 * 60),
    )
}

private fun placeOverlapGroup(
    group: List<TimedLesson>,
    output: MutableList<TimetablePlacement>,
) {
    val active = PriorityQueue(compareBy<ActiveLane>({ it.end }, { it.lane }))
    val available = PriorityQueue<Int>()
    val assigned = IntArray(group.size)
    var laneCount = 0
    group.forEachIndexed { index, item ->
        while (active.peek()?.let { it.end <= item.start } == true) {
            available.add(active.remove().lane)
        }
        val lane = if (available.isEmpty()) laneCount++ else available.remove()
        assigned[index] = lane
        active.add(ActiveLane(item.end, lane))
    }
    group.forEachIndexed { index, item ->
        output += TimetablePlacement(
            lesson = item.lesson,
            lane = assigned[index],
            laneCount = laneCount,
            topMinute = item.start,
            durationMinutes = item.end - item.start,
        )
    }
}

private fun Lesson.timed(): TimedLesson {
    val from = start.minuteOfDay()
    val until = end.minuteOfDay()
    require(from < until) { "课程结束时间必须晚于开始时间" }
    return TimedLesson(this, from, until)
}

private val timetableClock = Regex("([01][0-9]|2[0-3]):[0-5][0-9]")

private fun String.minuteOfDay(): Int {
    require(timetableClock.matches(this)) { "课程时间必须使用 HH:mm 格式" }
    return substring(0, 2).toInt() * 60 + substring(3, 5).toInt()
}
