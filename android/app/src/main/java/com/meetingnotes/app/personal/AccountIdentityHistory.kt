package com.meetingnotes.app.personal

import android.content.Context
import android.util.AtomicFile
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.time.Instant

@Serializable
internal data class AccountNicknameVersion(val nickname: String, val effectiveFrom: String)

internal fun nicknameAt(versions: List<AccountNicknameVersion>, occurredAt: Instant?): String? {
    occurredAt ?: return null
    check(versions.all { it.nickname.isNotBlank() })
    check(versions.zipWithNext().all { (a, b) -> Instant.parse(a.effectiveFrom) < Instant.parse(b.effectiveFrom) })
    return versions.lastOrNull { Instant.parse(it.effectiveFrom) <= occurredAt }?.nickname
}

@Serializable
private data class AccountNicknameHistory(val owner: String, val versions: List<AccountNicknameVersion>)

/** An observed nickname never becomes evidence for older notifications. No account switching. */
class AccountIdentityHistory(context: Context, private val owner: () -> String?) {
    private val atomic = AtomicFile(File(context.filesDir, "account_identity.json"))
    private val json = Json { ignoreUnknownKeys = true }

    @Synchronized
    fun recordNickname(nickname: String, effectiveAt: String) {
        val currentOwner = owner()?.takeIf { it.isNotBlank() } ?: return
        val name = nickname.trim().takeIf { it.isNotBlank() } ?: return
        val state = load(currentOwner) ?: AccountNicknameHistory(currentOwner, emptyList())
        if (state.versions.lastOrNull()?.nickname == name) return
        // A profile's updated_at may predate this installation by years. It does not prove
        // that the nickname was effective for all historical notifications on this device.
        val now = Instant.now()
        val observed = runCatching { Instant.parse(effectiveAt) }.getOrNull()?.coerceAtMost(now) ?: now
        val from = if (state.versions.isEmpty()) now else maxOf(
            observed, now, Instant.parse(state.versions.last().effectiveFrom).plusNanos(1),
        )
        val next = state.copy(versions = state.versions + AccountNicknameVersion(name, from.toString()))
        val stream = atomic.startWrite()
        try {
            stream.write(json.encodeToString(next).toByteArray())
            atomic.finishWrite(stream)
        } catch (failure: Exception) {
            atomic.failWrite(stream)
            throw failure
        }
    }

    @Synchronized
    fun nicknameAt(occurredAt: Instant?): String? {
        occurredAt ?: return null
        val currentOwner = owner()?.takeIf { it.isNotBlank() } ?: return null
        return load(currentOwner)?.versions?.let { nicknameAt(it, occurredAt) }
    }

    private fun load(currentOwner: String): AccountNicknameHistory? {
        if (!atomic.baseFile.exists()) return null
        val state = atomic.openRead().bufferedReader().use { json.decodeFromString<AccountNicknameHistory>(it.readText()) }
        check(state.owner == currentOwner) { "身份历史属于其他账号，请先恢复原账号" }
        check(state.versions.zipWithNext().all { (a, b) -> Instant.parse(a.effectiveFrom) < Instant.parse(b.effectiveFrom) })
        return state
    }
}
