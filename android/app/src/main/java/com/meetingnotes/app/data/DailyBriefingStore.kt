package com.meetingnotes.app.data

import android.content.Context
import android.util.AtomicFile
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.security.MessageDigest

@Serializable
private data class BriefingCacheEnvelope(val owner: String, val briefing: DailyBriefing)

/** Owner-keyed cache of the latest briefing for offline reading and notification checks. */
class DailyBriefingStore(context: Context, private val settings: SettingsStore) {
    private val directory = File(context.filesDir, "briefing-cache")
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    private fun file(owner: String): AtomicFile {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(owner.toByteArray()).joinToString("") { "%02x".format(it) }
        return AtomicFile(File(directory, "$digest.json"))
    }

    fun load(): DailyBriefing? = synchronized(lock) {
        val owner = settings.localDataOwnerScope
        if (owner.isBlank()) return@synchronized null
        val target = file(owner)
        if (!target.baseFile.exists() && !File(target.baseFile.path + ".bak").exists()) return@synchronized null
        val bytes = runCatching {
            target.openRead().use { input ->
                require(input.channel.size() <= MAX_BYTES) { "本机简报缓存过大" }
                input.readBytes()
            }
        }.getOrNull() ?: return@synchronized null
        runCatching {
            val snapshot = json.decodeFromString<BriefingCacheEnvelope>(bytes.toString(Charsets.UTF_8))
            check(snapshot.owner == owner) { "本机简报缓存归属不一致" }
            snapshot.briefing
        }.getOrNull()
    }

    fun save(expectedOwner: String, briefing: DailyBriefing) = synchronized(lock) {
        check(expectedOwner.isNotBlank() && settings.localDataOwnerScope == expectedOwner && settings.isPaired) {
            "连接状态已变化"
        }
        val bytes = json.encodeToString(BriefingCacheEnvelope(expectedOwner, briefing)).toByteArray()
        require(bytes.size <= MAX_BYTES) { "简报缓存超过 1 MiB" }
        directory.mkdirs()
        val target = file(expectedOwner)
        val stream = target.startWrite()
        try {
            stream.write(bytes)
            stream.fd.sync()
            target.finishWrite(stream)
        } catch (failure: Exception) {
            target.failWrite(stream)
            throw failure
        }
    }

    companion object {
        private val lock = Any()
        private const val MAX_BYTES = 1024 * 1024
    }
}
