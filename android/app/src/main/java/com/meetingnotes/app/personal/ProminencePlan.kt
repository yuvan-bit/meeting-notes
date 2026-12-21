package com.meetingnotes.app.personal

import com.meetingnotes.app.data.TodoItem
import java.time.Instant
import java.time.ZoneId

/** Emphasis is independent of task status. Reanalysis must preserve its first start and tombstone. */
object ProminencePlan {
    fun end(item: TodoItem, zone: ZoneId = ZoneId.systemDefault()): Instant? {
        val first = item.prominenceStartedAt?.let { runCatching { Instant.parse(it) }.getOrNull() } ?: return null
        return item.dueAt?.let { runCatching { Instant.parse(it) }.getOrNull() }
            ?: TodoDeadline.dateEnd(item, zone)
            ?: first.plusSeconds(24 * 3600)
    }

    /** Natural expiry is terminal too; retain this before applying a later deadline. */
    fun expired(item: TodoItem, now: Instant = Instant.now(), zone: ZoneId = ZoneId.systemDefault()): Boolean =
        item.prominenceStartedAt != null && item.prominenceCancelledAt == null &&
            end(item, zone)?.let { now >= it } == true

    fun active(item: TodoItem, now: Instant = Instant.now(), zone: ZoneId = ZoneId.systemDefault()): Boolean =
        item.status == "open" && item.forMe && item.assignee == "me" && item.deletedAt == null &&
            item.prominenceCancelledAt == null && item.prominenceStartedAt?.let {
                runCatching { now >= Instant.parse(it) && now < (end(item, zone) ?: now) }.getOrDefault(false)
            } == true
}
