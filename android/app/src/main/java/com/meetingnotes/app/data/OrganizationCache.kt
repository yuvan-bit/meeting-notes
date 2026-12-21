package com.meetingnotes.app.data

import android.content.Context
import android.util.AtomicFile
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.security.MessageDigest

@Serializable private data class ArchiveCacheEnvelope(val owner: String, val items: List<PersonalArchive>)

/** Owner-keyed snapshot for offline reading. Writes occur only after a complete server response. */
class OrganizationCache(context: Context, private val settings: SettingsStore) {
    private val directory = File(context.filesDir, "archive-cache")
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    private fun file(owner: String): AtomicFile {
        val digest = MessageDigest.getInstance("SHA-256").digest(owner.toByteArray()).joinToString("") { "%02x".format(it) }
        return AtomicFile(File(directory, "$digest.json"))
    }

    fun load(): List<PersonalArchive>? = synchronized(lock) {
        val owner = settings.localDataOwnerScope
        if (owner.isBlank()) return@synchronized null
        val target = file(owner)
        if (!target.baseFile.exists() && !File(target.baseFile.path + ".bak").exists()) return@synchronized null
        val bytes = target.openRead().use { input ->
            require(input.channel.size() <= MAX_BYTES) { "本机档案缓存过大，原数据已保留" }
            input.readBytes()
        }
        val snapshot = json.decodeFromString<ArchiveCacheEnvelope>(bytes.toString(Charsets.UTF_8))
        check(snapshot.owner == owner) { "本机档案缓存归属不一致" }
        snapshot.items
    }

    fun save(expectedOwner: String, items: List<PersonalArchive>) = synchronized(lock) {
        check(expectedOwner.isNotBlank() && settings.localDataOwnerScope == expectedOwner && settings.isPaired) { "连接状态已变化" }
        val bytes = json.encodeToString(ArchiveCacheEnvelope(expectedOwner, items)).toByteArray()
        require(bytes.size <= MAX_BYTES) { "档案缓存超过 12 MiB" }
        directory.mkdirs()
        val target = file(expectedOwner)
        val stream = target.startWrite()
        try {
            stream.write(bytes)
            stream.fd.sync()
            target.finishWrite(stream)
        } catch (failure: Exception) { target.failWrite(stream); throw failure }
    }

    companion object { private val lock = Any(); private const val MAX_BYTES = 12 * 1024 * 1024 }
}
