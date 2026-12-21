package com.meetingnotes.app.notify

import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.ZoneId
import java.time.ZonedDateTime

class DailyBriefingSchedulerTest {
    private val zone = ZoneId.of("Asia/Shanghai")

    private fun at(hour: Int, minute: Int, second: Int = 0): ZonedDateTime =
        ZonedDateTime.of(2026, 12, 22, hour, minute, second, 0, zone)

    @Test
    fun `triggers later the same day when the target time is still ahead`() {
        assertEquals(90 * 60_000L, DailyBriefingScheduler.nextTriggerDelayMillis(at(6, 0), 7 * 60 + 30))
        assertEquals(1_000L, DailyBriefingScheduler.nextTriggerDelayMillis(at(7, 29, 59), 7 * 60 + 30))
    }

    @Test
    fun `exact target time and later times roll over to the next day`() {
        assertEquals(24 * 3600_000L, DailyBriefingScheduler.nextTriggerDelayMillis(at(7, 30), 7 * 60 + 30))
        assertEquals(23 * 3600_000L + 30 * 60_000L, DailyBriefingScheduler.nextTriggerDelayMillis(at(8, 0), 7 * 60 + 30))
    }

    @Test
    fun `invalid minutes fall back to the default 0730`() {
        assertEquals(90 * 60_000L, DailyBriefingScheduler.nextTriggerDelayMillis(at(6, 0), -10))
        assertEquals(90 * 60_000L, DailyBriefingScheduler.nextTriggerDelayMillis(at(6, 0), 9999))
    }

    @Test
    fun `midnight target is reachable the same day`() {
        assertEquals(23 * 3600_000L + 59 * 60_000L, DailyBriefingScheduler.nextTriggerDelayMillis(at(0, 1), 0))
        assertEquals(24 * 3600_000L, DailyBriefingScheduler.nextTriggerDelayMillis(at(0, 0), 0))
    }
}
