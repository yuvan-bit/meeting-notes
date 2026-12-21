package com.meetingnotes.app.data

import com.meetingnotes.app.personal.TodoDeadline
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.temporal.TemporalAdjusters

enum class TodoGroup(val label: String) {
    SUGGESTED("待确认"),
    OVERDUE("逾期"),
    TODAY("今天"),
    TOMORROW("明天"),
    THIS_WEEK("本周"),
    LATER("以后"),
    UNSCHEDULED("待定"),
    COMPLETED("已完成"),
}

data class TodoSection(
    val group: TodoGroup,
    val items: List<TodoItem>,
)

object TodoGrouping {

    fun group(
        todos: List<TodoItem>,
        now: ZonedDateTime = ZonedDateTime.now(),
        zone: ZoneId = now.zone,
    ): List<TodoSection> {
        val today = now.withZoneSameInstant(zone).toLocalDate()
        val endOfWeek = today.with(TemporalAdjusters.nextOrSame(DayOfWeek.SUNDAY))
        val completedCutoff = now.minusDays(30)
        val buckets = linkedMapOf<TodoGroup, MutableList<TodoItem>>()
        todos.forEach { todo ->
            if (todo.deletedAt != null) return@forEach
            val group = when {
                todo.status == "dismissed" || todo.status == "cancelled" -> null
                todo.status == "done" -> {
                    val completed = parseInstant(todo.completedAt)
                        ?: parseInstant(todo.updatedAt)
                    if (completed != null && completed.isAfter(completedCutoff.toInstant())) {
                        TodoGroup.COMPLETED
                    } else {
                        null
                    }
                }
                todo.status == "suggested" -> TodoGroup.SUGGESTED
                else -> openGroup(todo, now, zone, today, endOfWeek)
            } ?: return@forEach
            buckets.getOrPut(group) { mutableListOf() } += todo
        }
        return TodoGroup.entries.mapNotNull { group ->
            val items = buckets[group] ?: return@mapNotNull null
            TodoSection(group, sort(items, group, zone))
        }
    }

    private fun openGroup(
        todo: TodoItem,
        now: ZonedDateTime,
        zone: ZoneId,
        today: LocalDate,
        endOfWeek: LocalDate,
    ): TodoGroup {
        val dueAt = parseInstant(todo.dueAt)
        if (dueAt != null) {
            if (!dueAt.isAfter(now.toInstant())) return TodoGroup.OVERDUE
            return dateGroup(dueAt.atZone(zone).toLocalDate(), today, endOfWeek)
        }
        val dueDate = parseDate(todo.dueDate)
        if (dueDate != null) {
            val sourceZone = TodoDeadline.zone(todo, zone) ?: return TodoGroup.UNSCHEDULED
            val sourceToday = now.withZoneSameInstant(sourceZone).toLocalDate()
            val sourceEndOfWeek = sourceToday.with(TemporalAdjusters.nextOrSame(DayOfWeek.SUNDAY))
            if (TodoDeadline.dateEnd(todo, zone)?.let { now.toInstant() >= it } == true) return TodoGroup.OVERDUE
            return dateGroup(dueDate, sourceToday, sourceEndOfWeek)
        }
        return TodoGroup.UNSCHEDULED
    }

    private fun dateGroup(
        date: LocalDate,
        today: LocalDate,
        endOfWeek: LocalDate,
    ): TodoGroup = when {
        date == today -> TodoGroup.TODAY
        date == today.plusDays(1) -> TodoGroup.TOMORROW
        !date.isAfter(endOfWeek) -> TodoGroup.THIS_WEEK
        else -> TodoGroup.LATER
    }

    private fun sort(
        items: List<TodoItem>,
        group: TodoGroup,
        zone: ZoneId,
    ): List<TodoItem> {
        val comparator = when (group) {
            TodoGroup.SUGGESTED -> compareByDescending<TodoItem> { it.createdAt }
            TodoGroup.COMPLETED -> compareByDescending<TodoItem> {
                it.completedAt ?: it.updatedAt
            }
            TodoGroup.UNSCHEDULED -> compareBy<TodoItem> { priorityRank(it.priority) }
                .thenBy { it.createdAt }
                .thenBy { it.id }
            else -> compareBy<TodoItem> { dueKey(it, zone) ?: Instant.MAX }
                .thenBy { priorityRank(it.priority) }
                .thenBy { it.createdAt }
                .thenBy { it.id }
        }
        return items.sortedWith(comparator)
    }

    private fun dueKey(todo: TodoItem, zone: ZoneId): Instant? {
        val dueAt = parseInstant(todo.dueAt)
        if (dueAt != null) return dueAt
        val dueDate = parseDate(todo.dueDate) ?: return null
        return dueDate.atStartOfDay(TodoDeadline.zone(todo, zone) ?: return null).toInstant()
    }

    private fun priorityRank(priority: String): Int = when (priority) {
        "high" -> 0
        "low" -> 2
        else -> 1
    }

    private fun parseInstant(value: String?): Instant? =
        value?.takeIf { it.isNotBlank() }?.let { runCatching { Instant.parse(it) }.getOrNull() }

    private fun parseDate(value: String?): LocalDate? =
        value?.takeIf { it.isNotBlank() }?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
}
