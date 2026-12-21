package com.meetingnotes.app.personal

import com.meetingnotes.app.data.TodoItem
import com.meetingnotes.app.data.TodoPendingOp
import com.meetingnotes.app.data.TodoStoreState
import com.meetingnotes.app.data.acknowledged
import com.meetingnotes.app.data.expiredProminence
import com.meetingnotes.app.data.stopProminence
import java.time.Instant
import java.time.ZoneId
import org.junit.Assert.*
import org.junit.Test

class ProminencePlanTest {
    private val first = Instant.parse("2026-12-18T12:00:00Z")
    private val item = TodoItem("recording-1", title = "提交实验报告", sourceNoteId = "note-1",
        prominenceStartedAt = first.toString(), createdAt = first.toString())

    @Test fun unknownDeadlineUsesFirstRecognitionWindow() {
        assertTrue(ProminencePlan.active(item, first))
        assertTrue(ProminencePlan.active(item, first.plusSeconds(86399)))
        assertFalse(ProminencePlan.active(item, first.plusSeconds(86400)))
        assertFalse(ProminencePlan.active(item, first.minusSeconds(1)))
        assertEquals(first.plusSeconds(86400), ProminencePlan.end(item))
        assertEquals(first.plusSeconds(86400), ProminencePlan.end(item.copy(updatedAt = first.plusSeconds(999).toString())))
    }

    @Test fun explicitDateTimeAndLocalDateUseDeadlineIncludingDst() {
        val deadline = first.plusSeconds(600)
        val due = item.copy(dueAt = deadline.toString())
        assertTrue(ProminencePlan.active(due, deadline.minusMillis(1)))
        assertFalse(ProminencePlan.active(due, deadline))
        val spring = item.copy(prominenceStartedAt = "2026-03-08T05:00:00Z", dueDate = "2026-03-08")
        assertEquals(Instant.parse("2026-03-09T04:00:00Z"), ProminencePlan.end(spring, ZoneId.of("America/New_York")))
    }

    @Test fun cancelledCompletedSuggestedOrOtherPersonNeverBecomeProminent() {
        listOf(item.copy(status = "suggested"), item.copy(status = "done"), item.copy(forMe = false),
            item.copy(assignee = "other"), item.copy(deletedAt = first.toString()),
            item.copy(prominenceCancelledAt = first.toString()), item.copy(prominenceStartedAt = null)).forEach {
            assertFalse(ProminencePlan.active(it, first))
        }
        val reopened = item.copy(prominenceCancelledAt = first.toString(), status = "open", dueAt = first.plusSeconds(100000).toString())
        assertFalse(ProminencePlan.active(reopened, first.plusSeconds(10)))
    }

    @Test fun elapsedWindowPersistsOneStopAndOutboxWithoutCompletingOrEditingTask() {
        val state = TodoStoreState(items = listOf(item))
        assertEquals(state, state.expiredProminence(first.plusSeconds(86399)))
        val ended = state.expiredProminence(first.plusSeconds(86400))
        val task = ended.items.single()
        assertEquals("open", task.status)
        assertFalse(task.manuallyEdited)
        assertNull(task.deletedAt)
        assertEquals(first.plusSeconds(86400).toString(), task.prominenceCancelledAt)
        assertEquals(item.prominenceStartedAt, task.prominenceStartedAt)
        val op = ended.pendingOps.single()
        assertEquals("update", op.type)
        assertEquals(item.id, op.todoId)
        assertEquals(setOf("prominence_cancelled_at", "client_updated_at"), op.body!!.keys)
        assertEquals(ended, ended.expiredProminence(first.plusSeconds(90000)))
        assertFalse(ProminencePlan.active(task.copy(dueAt = first.plusSeconds(200000).toString()), first.plusSeconds(90000)))
    }

    @Test fun offlineStopSurvivesServerIdAssignmentAndLateScheduleResponse() {
        val local = item.copy(id = "local_1", reminderKey = "stable-reminder")
        val create = TodoPendingOp("create", local.id)
        val state = TodoStoreState(items = listOf(local), pendingOps = listOf(create))
            .stopProminence(setOf(local.id), first.plusSeconds(1))
        val remote = item.copy(id = "server_1", dueAt = first.plusSeconds(10000).toString(), updatedAt = first.toString())
        val assigned = state.acknowledged(create, remote)
        assertEquals("server_1", assigned.pendingOps.single().todoId)
        assertEquals("stable-reminder", assigned.items.single().reminderKey)
        assertNotNull(assigned.items.single().prominenceCancelledAt)
        val complete = assigned.acknowledged(assigned.pendingOps.single(), remote)
        assertTrue(complete.pendingOps.isEmpty())
        assertNotNull(complete.items.single().prominenceCancelledAt)
        assertEquals(local.prominenceStartedAt, complete.items.single().prominenceStartedAt)
        assertFalse(ProminencePlan.active(complete.items.single(), first.plusSeconds(2)))
    }

    @Test fun explicitAndDateOnlyExpiryUseOriginalWindowBeforeRescheduling() {
        val timed = item.copy(dueAt = first.plusSeconds(60).toString())
        assertFalse(ProminencePlan.expired(timed, first.plusSeconds(59)))
        assertTrue(ProminencePlan.expired(timed, first.plusSeconds(60)))
        val date = item.copy(prominenceStartedAt = "2026-03-08T05:00:00Z", dueDate = "2026-03-08")
        val before = Instant.parse("2026-03-09T03:59:59Z")
        val end = Instant.parse("2026-03-09T04:00:00Z")
        val zone = ZoneId.of("America/New_York")
        assertEquals(TodoStoreState(items = listOf(date)), TodoStoreState(items = listOf(date)).expiredProminence(before, zone))
        assertNotNull(TodoStoreState(items = listOf(date)).expiredProminence(end, zone).items.single().prominenceCancelledAt)
    }

    @Test fun sourceCalendarZoneWinsAcrossDevicesAndDstTransitions() {
        listOf("2026-03-08" to "2026-03-09T04:00:00Z", "2026-11-01" to "2026-11-02T05:00:00Z").forEach { (day, end) ->
            val task = item.copy(dueDate = day, dueTimezone = "America/New_York",
                prominenceStartedAt = day + "T05:00:00Z")
            listOf("Asia/Shanghai", "America/Los_Angeles", "UTC").forEach { viewingZone ->
                val zone = ZoneId.of(viewingZone)
                assertEquals(Instant.parse(end), ProminencePlan.end(task, zone))
                assertFalse(ProminencePlan.expired(task, Instant.parse(end).minusMillis(1), zone))
                assertTrue(ProminencePlan.expired(task, Instant.parse(end), zone))
                val ended = TodoStoreState(items = listOf(task)).expiredProminence(Instant.parse(end), zone)
                assertNotNull(ended.items.single().prominenceCancelledAt)
                assertFalse(ProminencePlan.active(ended.items.single().copy(dueDate = "2026-12-30"), Instant.parse(end), zone))
            }
        }
    }

    @Test fun timezoneSurvivesServerIdAssignmentAndLegacyResponsesForSameDate() {
        val local = item.copy(id = "local_date", dueDate = "2026-12-20", dueTimezone = "Asia/Shanghai")
        val create = TodoPendingOp("create", local.id)
        val assigned = TodoStoreState(items = listOf(local), pendingOps = listOf(create)).acknowledged(
            create, local.copy(id = "server_date", dueTimezone = null))
        assertEquals("Asia/Shanghai", assigned.items.single().dueTimezone)
        val changed = TodoStoreState(items = listOf(local), pendingOps = listOf(create)).acknowledged(
            create, local.copy(id = "server_date", dueDate = "2026-12-21", dueTimezone = null))
        assertNull(changed.items.single().dueTimezone)
    }

    @Test fun sourceCalendarEndUsesFirstValidInstantAtMidnightTransitions() {
        listOf(
            Triple("2026-09-05", "America/Santiago", "2026-09-06T04:00:00Z"),
            Triple("2026-10-31", "America/Havana", "2026-11-01T04:00:00Z"),
            Triple("2011-12-29", "Pacific/Apia", "2011-12-30T10:00:00Z"),
        ).forEach { (day, source, end) ->
            val task = item.copy(dueDate = day, dueTimezone = source)
            assertEquals(Instant.parse(end), ProminencePlan.end(task, ZoneId.of("Asia/Shanghai")))
        }
    }
}
