package com.meetingnotes.app.course

import org.junit.Assert.*
import org.junit.Test

class AcademicQrFlowTest {
    private fun waiting(page: Int = 1) = requireNotNull(AcademicQrFlow(page).claimEntry(page)).ready(page)

    @Test fun repeatedPageFinishesCannotStartTwoEntryReads() {
        val fetching = requireNotNull(AcademicQrFlow(1).claimEntry(1))
        assertNull(fetching.claimEntry(1))
        val scanned = fetching.ready(1).polled(1, AcademicQrStatus.SCANNED)
        assertNull(scanned.claimEntry(1))
        assertFalse(scanned.acceptsEntry(1))
        assertEquals(AcademicQrPhase.SCANNED, scanned.phase)
        assertEquals("", scanned.problem)
    }

    @Test fun lateEntryOrPollFromPreviousPageCannotReplaceNewPage() {
        val newPage = AcademicQrFlow(2)
        assertNull(newPage.claimEntry(1))
        assertEquals(newPage, newPage.ready(1))
        assertEquals(newPage, newPage.failed(1, "old error"))
        assertEquals(newPage, newPage.polled(1, AcademicQrStatus.CONFIRMED))
    }

    @Test fun canceledOrResetScanRestoresWaitingState() {
        val scanned = waiting().polled(1, AcademicQrStatus.SCANNED)
        assertFalse(scanned.busy)
        assertEquals(AcademicQrPhase.WAITING, scanned.polled(1, AcademicQrStatus.CANCELED).phase)
        assertEquals(AcademicQrPhase.WAITING, scanned.polled(1, AcademicQrStatus.WAITING).phase)
    }

    @Test fun callbackNavigationFailureRestoresRetryAndRemovesSuccessState() {
        val completing = waiting().polled(1, AcademicQrStatus.CONFIRMED)
        assertTrue(completing.busy)
        assertNull(completing.claimEntry(1))
        val failed = completing.failed(1, "跳转失败，请重试。")
        assertEquals(AcademicQrPhase.FAILED, failed.phase)
        assertFalse(failed.busy)
        assertEquals("跳转失败，请重试。", failed.status)
        assertFalse(failed.acceptsEntry(1))
        assertEquals(failed, failed.polled(1, AcademicQrStatus.SCANNED))
    }

    @Test fun refreshCreatesNewEntryWithoutReusingCompletedCallback() {
        val completed = waiting().polled(1, AcademicQrStatus.CONFIRMED)
        assertFalse(completed.acceptsEntry(1))
        val fresh = AcademicQrFlow(2)
        assertEquals("", fresh.problem)
        assertNotNull(fresh.claimEntry(2))
        assertNull(fresh.claimEntry(1))
    }
}
