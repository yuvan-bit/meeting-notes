package com.meetingnotes.app.data

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files

class AccountAvatarCacheTest {
    @Test fun `asset ids accept server ids and reject paths or blanks`() {
        assertTrue(AccountAvatarCache.isValidAssetId("abc123"))
        assertTrue(AccountAvatarCache.isValidAssetId("A_1-2"))
        assertFalse(AccountAvatarCache.isValidAssetId(null))
        assertFalse(AccountAvatarCache.isValidAssetId(""))
        assertFalse(AccountAvatarCache.isValidAssetId("../secret"))
        assertFalse(AccountAvatarCache.isValidAssetId("a/b"))
        assertFalse(AccountAvatarCache.isValidAssetId("a".repeat(101)))
    }

    @Test fun `owner digest is stable and owner scoped`() {
        assertEquals(AccountAvatarCache.ownerDigest("user-a"), AccountAvatarCache.ownerDigest("user-a"))
        assertNotEquals(AccountAvatarCache.ownerDigest("user-a"), AccountAvatarCache.ownerDigest("user-b"))
        assertEquals(24, AccountAvatarCache.ownerDigest("user-a").length)
    }

    @Test fun `cache round trips avatar bytes per owner and asset id`() {
        val dir = Files.createTempDirectory("avatar-cache-test").toFile()
        try {
            val bytes = byteArrayOf(1, 2, 3, 4, 5)
            val written = AccountAvatarCache.writeCached(dir, "owner-a", "asset-1", bytes)
            assertNotNull(written)
            assertArrayEquals(bytes, AccountAvatarCache.readCached(dir, "owner-a", "asset-1"))
            assertNull(AccountAvatarCache.readCached(dir, "owner-b", "asset-1"))
            assertNull(AccountAvatarCache.readCached(dir, "owner-a", "asset-2"))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test fun `cache refuses invalid id or empty bytes and never leaves draft path shared`() {
        val dir = Files.createTempDirectory("avatar-cache-test").toFile()
        try {
            assertNull(AccountAvatarCache.writeCached(dir, "owner-a", "../escape", byteArrayOf(1)))
            assertNull(AccountAvatarCache.writeCached(dir, "owner-a", "asset-1", ByteArray(0)))
            assertNull(AccountAvatarCache.readCached(dir, "owner-a", "../escape"))
            assertNull(AccountAvatarCache.cachedFile(dir, "owner-a", "asset-1")?.takeIf { it.exists() })
            val draftA = AccountAvatarCache.draftFile(dir, "owner-a")
            val draftB = AccountAvatarCache.draftFile(dir, "owner-b")
            assertNotEquals(draftA.absolutePath, draftB.absolutePath)
        } finally {
            dir.deleteRecursively()
        }
    }
}
