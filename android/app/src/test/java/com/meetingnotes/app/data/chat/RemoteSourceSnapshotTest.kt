package com.meetingnotes.app.data.chat

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RemoteSourceSnapshotTest {
    @Test
    fun trustedWindowIncludesItsBoundaryAndRejectsStaleOrFutureSnapshots() {
        val maxAge = 6 * 60 * 60_000L
        val syncedAt = 1_000_000L

        assertTrue(isRemoteSourceSnapshotFresh(syncedAt, syncedAt, maxAge))
        assertTrue(isRemoteSourceSnapshotFresh(syncedAt, syncedAt + maxAge, maxAge))
        assertFalse(isRemoteSourceSnapshotFresh(syncedAt, syncedAt + maxAge + 1, maxAge))
        assertFalse(isRemoteSourceSnapshotFresh(syncedAt, syncedAt - 1, maxAge))
        assertFalse(isRemoteSourceSnapshotFresh(0, syncedAt, maxAge))
        assertFalse(isRemoteSourceSnapshotFresh(-1, syncedAt, maxAge))
    }
}
