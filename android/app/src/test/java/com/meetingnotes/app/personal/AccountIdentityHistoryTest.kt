package com.meetingnotes.app.personal

import java.time.Instant
import org.junit.Assert.*
import org.junit.Test

class AccountIdentityHistoryTest {
    private val first = Instant.parse("2026-12-17T01:00:00Z")
    private val second = first.plusSeconds(3600)
    private val history = listOf(AccountNicknameVersion("旧昵称", first.toString()),
        AccountNicknameVersion("新昵称", second.toString()))

    @Test fun observedNicknameIsNotAppliedToOlderOrUnknownTime() {
        assertNull(nicknameAt(history, first.minusNanos(1)))
        assertNull(nicknameAt(history, null))
        assertEquals("旧昵称", nicknameAt(history, first))
        assertEquals("旧昵称", nicknameAt(history, second.minusNanos(1)))
        assertEquals("新昵称", nicknameAt(history, second))
    }

    @Test(expected = IllegalStateException::class)
    fun invalidHistoryDoesNotGuessNewestNickname() { nicknameAt(history.reversed(), second) }
}
