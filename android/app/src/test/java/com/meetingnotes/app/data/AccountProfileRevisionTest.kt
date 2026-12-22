package com.meetingnotes.app.data

import org.junit.Assert.assertEquals
import org.junit.Test

class AccountProfileRevisionTest {
    @Test fun `profile cache writes bump the revision observed by Today`() {
        val settings = SettingsStore(
            MemoryPreferences(),
            encryptToken = { "test-encrypted:$it" },
            decryptToken = { it.removePrefix("test-encrypted:") },
        )
        settings.savePairing("https://server.example", "token", "device", "A", userId = "1001")
        val before = settings.accountProfileRevision.value
        settings.cacheAccountProfile(AccountProfile(nickname = "第一版", userId = "1001"))
        val afterFirst = settings.accountProfileRevision.value
        settings.cacheAccountProfile(AccountProfile(nickname = "第一版", avatarAssetId = "asset-1", userId = "1001"))
        val afterSecond = settings.accountProfileRevision.value
        assertEquals(before + 1, afterFirst)
        assertEquals(afterFirst + 1, afterSecond)
    }
}
