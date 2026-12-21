package com.meetingnotes.app.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Duration
import java.time.ZoneId
import java.time.ZonedDateTime

class TodoGroupingTest {

    private val zone = ZoneId.of("Asia/Shanghai")
    private val now = ZonedDateTime.of(2026, 11, 10, 9, 0, 0, 0, zone)

    private fun todo(
        id: String,
        title: String = id,
        status: String = "open",
        dueAt: String? = null,
        dueDate: String? = null,
        priority: String = "normal",
        createdAt: String = "2026-11-09T00:00:00Z",
        completedAt: String? = null,
        deletedAt: String? = null,
    ) = TodoItem(
        id = id,
        title = title,
        status = status,
        dueAt = dueAt,
        dueDate = dueDate,
        priority = priority,
        createdAt = createdAt,
        updatedAt = createdAt,
        completedAt = completedAt,
        deletedAt = deletedAt,
    )

    @Test
    fun `new earlier todo is inserted before existing today items`() {
        val later = todo("later", dueAt = "2026-11-10T10:00:00+08:00")
        val earlier = todo("earlier", dueAt = "2026-11-10T09:30:00+08:00")
        val sections = TodoGrouping.group(listOf(later, earlier), now, zone)
        assertEquals(listOf("earlier", "later"), sections.first { it.group == TodoGroup.TODAY }.items.map { it.id })
    }

    @Test
    fun `groups follow required order`() {
        val items = listOf(
            todo("suggested", status = "suggested"),
            todo("overdue", dueDate = "2026-11-09"),
            todo("today", dueDate = "2026-11-10"),
            todo("tomorrow", dueDate = "2026-11-11"),
            todo("week", dueDate = "2026-11-15"),
            todo("later", dueDate = "2026-11-20"),
            todo("unscheduled"),
            todo("done", status = "done", completedAt = "2026-11-10T01:00:00Z"),
        )
        val groups = TodoGrouping.group(items, now, zone).map { it.group }
        assertEquals(
            listOf(
                TodoGroup.SUGGESTED,
                TodoGroup.OVERDUE,
                TodoGroup.TODAY,
                TodoGroup.TOMORROW,
                TodoGroup.THIS_WEEK,
                TodoGroup.LATER,
                TodoGroup.UNSCHEDULED,
                TodoGroup.COMPLETED,
            ),
            groups,
        )
    }

    @Test
    fun `all day comes before timed on the same date`() {
        val timed = todo("timed", dueAt = "2026-11-10T18:00:00+08:00")
        val allDay = todo("all-day", dueDate = "2026-11-10")
        val items = TodoGrouping.group(listOf(timed, allDay), now, zone)
            .first { it.group == TodoGroup.TODAY }
            .items
        assertEquals(listOf("all-day", "timed"), items.map { it.id })
    }

    @Test
    fun `priority breaks ties then created time then id`() {
        val items = listOf(
            todo("low", dueDate = "2026-11-10", priority = "low"),
            todo("normal", dueDate = "2026-11-10", priority = "normal"),
            todo("high-b", dueDate = "2026-11-10", priority = "high", createdAt = "2026-11-09T02:00:00Z"),
            todo("high-a", dueDate = "2026-11-10", priority = "high", createdAt = "2026-11-09T01:00:00Z"),
        )
        val ids = TodoGrouping.group(items, now, zone)
            .first { it.group == TodoGroup.TODAY }
            .items.map { it.id }
        assertEquals(listOf("high-a", "high-b", "normal", "low"), ids)
    }

    @Test
    fun `completed older than thirty days is hidden`() {
        val recent = todo(
            "recent",
            status = "done",
            completedAt = now.minus(Duration.ofDays(10)).toInstant().toString(),
        )
        val old = todo(
            "old",
            status = "done",
            completedAt = now.minus(Duration.ofDays(31)).toInstant().toString(),
        )
        val sections = TodoGrouping.group(listOf(recent, old), now, zone)
        assertEquals(listOf("recent"), sections.first { it.group == TodoGroup.COMPLETED }.items.map { it.id })
    }

    @Test
    fun `dismissed cancelled and deleted are hidden`() {
        val items = listOf(
            todo("dismissed", status = "dismissed"),
            todo("cancelled", status = "cancelled"),
            todo("deleted", deletedAt = "2026-11-10T00:00:00Z"),
        )
        assertTrue(TodoGrouping.group(items, now, zone).isEmpty())
    }

    @Test
    fun `utc due time is grouped by local date`() {
        val item = todo("late", dueAt = "2026-11-10T16:30:00Z")
        val sections = TodoGrouping.group(listOf(item), now, zone)
        assertEquals(TodoGroup.TOMORROW, sections.single().group)
    }

    @Test
    fun `midnight boundary uses local today`() {
        val justAfterMidnight = now.withHour(0).withMinute(1)
        val item = todo("today", dueDate = "2026-11-10")
        val sections = TodoGrouping.group(listOf(item), justAfterMidnight, zone)
        assertEquals(TodoGroup.TODAY, sections.single().group)
    }

    @Test
    fun `source date stays today until its own midnight on every viewing device`() {
        val item = todo("source-date", dueDate = "2026-03-08").copy(dueTimezone = "America/New_York")
        listOf("Asia/Shanghai", "America/Los_Angeles", "UTC").forEach { viewingZone ->
            val view = ZoneId.of(viewingZone)
            val before = java.time.Instant.parse("2026-03-09T03:59:59Z").atZone(view)
            val ended = before.plusSeconds(1)
            assertEquals(TodoGroup.TODAY, TodoGrouping.group(listOf(item), before, view).single().group)
            assertEquals(TodoGroup.OVERDUE, TodoGrouping.group(listOf(item), ended, view).single().group)
        }
    }

    @Test
    fun `source calendar start keeps ordering stable across viewing zones`() {
        val shanghai = todo("shanghai", dueDate = "2026-11-10").copy(dueTimezone = "Asia/Shanghai")
        val newYork = todo("new-york", dueDate = "2026-11-10").copy(dueTimezone = "America/New_York")
        listOf("Asia/Shanghai", "America/Los_Angeles", "UTC").forEach { viewingZone ->
            val view = ZoneId.of(viewingZone)
            val at = java.time.Instant.parse("2026-11-10T15:00:00Z").atZone(view)
            assertEquals(listOf("shanghai", "new-york"), TodoGrouping.group(listOf(newYork, shanghai), at, view).single().items.map { it.id })
        }
    }
}
