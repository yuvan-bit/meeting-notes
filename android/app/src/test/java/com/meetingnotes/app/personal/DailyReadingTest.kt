package com.meetingnotes.app.personal

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DailyReadingTest {
    @Test
    fun `offline selection is stable within the local day and changes the next day`() {
        val day = LocalDate.of(2026, 12, 18)
        assertEquals(DailyReadings.forDate(day), DailyReadings.forDate(day))
        assertNotEquals(DailyReadings.forDate(day), DailyReadings.forDate(day.plusDays(1)))
        assertTrue(DailyReadings.entries.all { it.source.startsWith("《") && it.meaning.isNotBlank() && it.author.isNotBlank() })
    }

    @Test
    fun `timezone and DST are resolved from local date not UTC midnight`() {
        val instant = Instant.parse("2026-12-18T02:00:00Z")
        val newYork = instant.atZone(ZoneId.of("America/New_York")).toLocalDate()
        val shanghai = instant.atZone(ZoneId.of("Asia/Shanghai")).toLocalDate()
        assertNotEquals(DailyReadings.forDate(newYork), DailyReadings.forDate(shanghai))
        val zone = ZoneId.of("America/New_York")
        val before = Instant.parse("2026-11-01T05:30:00Z").atZone(zone).toLocalDate()
        val after = Instant.parse("2026-11-01T06:30:00Z").atZone(zone).toLocalDate()
        assertEquals(DailyReadings.forDate(before), DailyReadings.forDate(after))
    }
}
