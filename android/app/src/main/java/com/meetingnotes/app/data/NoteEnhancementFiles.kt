package com.meetingnotes.app.data

import android.content.Context
import android.util.AtomicFile
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.security.MessageDigest

/** One process-wide lock serializes each owner's small cache/draft files. */
object NoteEnhancementFiles {
    private val lock = Any()
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private fun digest(value: String) = MessageDigest.getInstance("SHA-256").digest(value.toByteArray()).joinToString("") { "%02x".format(it) }
    fun directory(context: Context, owner: String, jobId: String): File {
        require(owner.isNotBlank()) { "笔记资料尚未绑定账号" }
        return File(context.filesDir, "note-learning/${digest(owner)}/${digest(jobId)}").apply { mkdirs() }
    }
    fun load(directory: File): NoteEnhancements? = synchronized(lock) {
        val raw = read(File(directory, "enhancements.json")) ?: return@synchronized null
        try { json.decodeFromString<NoteEnhancements>(raw) } catch (_: Exception) { throw IOException("笔记高亮缓存损坏，已保留原文件") }
    }
    fun loadDraft(directory: File): NoteLearningDraft = synchronized(lock) {
        val raw = read(File(directory, "draft.json")) ?: return@synchronized NoteLearningDraft()
        try { json.decodeFromString<NoteLearningDraft>(raw) } catch (_: Exception) { throw IOException("学习提问草稿损坏，已保留原文件") }
    }
    fun save(directory: File, data: NoteEnhancements) = synchronized(lock) { write(File(directory, "enhancements.json"), json.encodeToString(data)) }
    fun saveDraft(directory: File, data: NoteLearningDraft) = synchronized(lock) { write(File(directory, "draft.json"), json.encodeToString(data)) }
    fun savePending(directory: File, name: String, bytes: ByteArray) = synchronized(lock) {
        require(name.matches(Regex("pending-[a-f0-9-]+[.]img")) && bytes.size <= 8 * 1024 * 1024)
        writeBytes(File(directory, name), bytes)
    }
    fun loadPending(directory: File, name: String): ByteArray? = synchronized(lock) {
        require(name.matches(Regex("pending-[a-f0-9-]+[.]img")))
        readBytes(File(directory, name), 8 * 1024 * 1024)
    }
    fun deletePending(directory: File, name: String) = synchronized(lock) {
        require(name.matches(Regex("pending-[a-f0-9-]+[.]img")))
        AtomicFile(File(directory, name)).delete()
    }
    fun saveImage(directory: File, name: String, bytes: ByteArray) = synchronized(lock) {
        require(name.matches(Regex("img_[A-Za-z0-9_-]{8,80}-(thumb|full)[.]jpg")) && bytes.size <= 10 * 1024 * 1024)
        writeBytes(File(directory, name), bytes)
    }
    fun loadImage(directory: File, name: String): ByteArray? = synchronized(lock) {
        require(name.matches(Regex("img_[A-Za-z0-9_-]{8,80}-(thumb|full)[.]jpg")))
        readBytes(File(directory, name), 10 * 1024 * 1024)
    }
    fun deleteImage(directory: File, name: String) = synchronized(lock) {
        require(name.matches(Regex("img_[A-Za-z0-9_-]{8,80}-(thumb|full)[.]jpg")))
        AtomicFile(File(directory, name)).delete()
    }
    private fun read(file: File): String? = try { AtomicFile(file).openRead().use { it.readBytes().decodeToString() } } catch (e: FileNotFoundException) {
        if (file.exists() || File(file.path + ".bak").exists()) throw IOException("笔记缓存无法读取，已保留原文件", e)
        null
    }
    private fun readBytes(file: File, maximumBytes: Int): ByteArray? = try {
        AtomicFile(file).openRead().use { input ->
            val output = java.io.ByteArrayOutputStream()
            val buffer = ByteArray(32 * 1024)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                if (output.size() + count > maximumBytes) throw IOException("照片缓存过大，原文件已保留")
                output.write(buffer, 0, count)
            }
            output.toByteArray()
        }
    } catch (e: FileNotFoundException) {
        if (file.exists() || File(file.path + ".bak").exists()) throw IOException("照片缓存无法读取，原文件已保留", e)
        null
    }
    private fun write(file: File, raw: String) {
        writeBytes(file, raw.toByteArray())
    }
    private fun writeBytes(file: File, bytes: ByteArray) {
        val atomic = AtomicFile(file)
        val output = atomic.startWrite()
        try { output.write(bytes); atomic.finishWrite(output) } catch (e: Exception) { atomic.failWrite(output); throw e }
    }
}
