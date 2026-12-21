package com.meetingnotes.app.personal

import com.meetingnotes.app.data.TodoItem
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/** Date-only tasks keep the source calendar zone when viewed on another device. */
object TodoDeadline {
    fun zone(item: TodoItem, legacyZone: ZoneId = ZoneId.systemDefault()): ZoneId? =
        if (item.dueTimezone == null) legacyZone else runCatching {
            require(item.dueTimezone in ZoneId.getAvailableZoneIds())
            ZoneId.of(item.dueTimezone)
        }.getOrNull()

    fun dateEnd(item: TodoItem, legacyZone: ZoneId = ZoneId.systemDefault()): Instant? {
        val date = item.dueDate ?: return null
        val sourceZone = zone(item, legacyZone) ?: return null
        return runCatching { LocalDate.parse(date).plusDays(1).atStartOfDay(sourceZone).toInstant() }.getOrNull()
    }
}
