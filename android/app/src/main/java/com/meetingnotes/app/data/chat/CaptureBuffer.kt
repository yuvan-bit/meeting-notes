package com.meetingnotes.app.data.chat

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.time.Instant

/** 上传后只保留短期事件 ID，重连时不再重复建任务。 */
private class QueueDb(context: Context, name: String) : SQLiteOpenHelper(context, name, null, 1) {
    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE events (id TEXT PRIMARY KEY, captured INTEGER NOT NULL, payload TEXT)")
        db.execSQL("CREATE INDEX event_time ON events(captured)")
        db.execSQL("CREATE TABLE windows (id TEXT PRIMARY KEY, posted INTEGER NOT NULL, hashes TEXT NOT NULL)")
        db.execSQL("CREATE TABLE metadata (id INTEGER PRIMARY KEY, state TEXT NOT NULL)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
}

class CaptureBuffer(context: Context, name: String = "chat_capture") {
    private val legacy = File(context.filesDir, "$name.json")
    private val db = QueueDb(context.applicationContext, "$name.db")
    private val json = Json { ignoreUnknownKeys = true }
    private val current = MutableStateFlow(CaptureBufferState())
    val state: StateFlow<CaptureBufferState> = current.asStateFlow()
    private var loaded = false

    init {
        CoroutineScope(Dispatchers.IO).launch { runCatching { pending() } }
    }

    // Serialized with add/remove. The legacy file survives until the transaction has committed.
    private fun restore(sql: SQLiteDatabase): CaptureBufferState {
        if (loaded) return current.value
        val saved = sql.rawQuery("SELECT state FROM metadata WHERE id=1", null).use {
            if (it.moveToFirst()) json.decodeFromString<CaptureBufferState>(it.getString(0)) else null
        }
        val old = if (saved == null && legacy.isFile) {
            // 拒绝让旧版中断写入留下的损坏文件阻止所有后续接收。
            val raw = legacy.readText()
            runCatching { json.decodeFromString<CaptureBufferState>(raw) }
                .getOrElse { current.value.copy(failures = current.value.failures + 1) }
        } else null
        var invalid = 0
        old?.items?.forEach {
            if (runCatching { Instant.parse(it.capturedAt) }.isSuccess) insert(sql, it) else invalid++
        }
        val items = mutableListOf<CapturedMessage>()
        sql.rawQuery("SELECT payload FROM events WHERE payload IS NOT NULL ORDER BY rowid", null).use {
            while (it.moveToNext()) items += json.decodeFromString<CapturedMessage>(it.getString(0))
        }
        val restored = saved ?: old ?: current.value
        return restored.copy(version = 2, items = items, failures = restored.failures + invalid)
    }

    private fun insert(sql: SQLiteDatabase, message: CapturedMessage, retainBody: Boolean = true): Boolean {
        val row = ContentValues().apply {
            put("id", message.clientMsgId)
            put("captured", Instant.parse(message.capturedAt).toEpochMilli())
            if (retainBody) put("payload", json.encodeToString(message))
        }
        return sql.insertWithOnConflict("events", null, row, SQLiteDatabase.CONFLICT_IGNORE) != -1L
    }

    private fun acknowledge(sql: SQLiteDatabase, ids: Collection<String>) {
        ids.chunked(500).forEach { chunk ->
            val slots = chunk.joinToString(",") { "?" }
            sql.execSQL("UPDATE events SET payload=NULL WHERE id IN ($slots)", chunk.toTypedArray())
        }
    }

    @Synchronized
    private fun change(
        clear: Boolean = false,
        update: (SQLiteDatabase, CaptureBufferState) -> CaptureBufferState,
    ): CaptureBufferState {
        try {
            val sql = db.writableDatabase
            val next: CaptureBufferState
            sql.beginTransaction()
            try {
                val before = if (clear) CaptureBufferState(version = 2) else restore(sql)
                val cutoff = System.currentTimeMillis() - TTL_MS
                val expired = sql.delete("events", "captured < ? AND payload IS NOT NULL", arrayOf(cutoff.toString()))
                sql.delete("events", "captured < ?", arrayOf(cutoff.toString()))
                sql.delete("windows", "posted < ?", arrayOf(cutoff.toString()))
                val pruned = if (expired == 0) before else before.copy(
                    items = before.items.filter { Instant.parse(it.capturedAt).toEpochMilli() >= cutoff },
                    expired = before.expired + expired,
                )
                val result = update(sql, pruned)
                val excess = (result.items.size - MAX_ITEMS).coerceAtLeast(0)
                if (excess > 0) acknowledge(sql, result.items.take(excess).map { it.clientMsgId })
                val limited = if (excess == 0) result else result.copy(
                    items = result.items.drop(excess), overflow = result.overflow + excess,
                )
                next = if (expired == 0 && excess == 0) limited else limited.trimLocalPending()
                sql.execSQL("INSERT OR REPLACE INTO metadata VALUES(1, ?)",
                    arrayOf(json.encodeToString(next.copy(items = emptyList()))))
                sql.setTransactionSuccessful()
            } finally {
                sql.endTransaction()
            }
            if (!loaded || clear) legacy.delete()
            loaded = true
            current.value = next
            return next
        } catch (e: Exception) {
            markFailure()
            throw e
        }
    }

    fun add(messages: List<CapturedMessage>): Int = accept(messages).size

    private fun repeatedLines(
        sql: SQLiteDatabase,
        window: NotificationWindow,
        messages: List<CapturedMessage>,
    ): Int {
        val hashes = messages.map { ChatText.hash(it.sender.orEmpty() + "\u0000" + it.contentHash) }
        val previous = sql.rawQuery("SELECT posted, hashes FROM windows WHERE id=?", arrayOf(window.key)).use {
            if (!it.moveToFirst()) null else it.getLong(0) to it.getString(1).split(',')
        }
        if (previous != null && previous.first >= window.posted) return 0
        sql.execSQL("INSERT OR REPLACE INTO windows VALUES(?, ?, ?)",
            arrayOf(window.key, window.posted, hashes.joinToString(",")))
        if (previous == null || window.posted - previous.first > 5 * 60_000L) return 0
        return NotificationWindow.overlap(previous.second, hashes)
    }

    fun accept(messages: List<CapturedMessage>, window: NotificationWindow? = null,
               checkLocally: Boolean = true): List<CapturedMessage> {
        val fresh = mutableListOf<CapturedMessage>()
        change { sql, before ->
            val skip = if (window == null) 0 else repeatedLines(sql, window, messages)
            messages.forEachIndexed { i, item ->
                if (insert(sql, item, retainBody = i >= skip) && i >= skip) fresh += item
            }
            before.copy(
                items = before.items + fresh,
                localPending = if (checkLocally) before.localPending + fresh.map { it.clientMsgId } else before.localPending,
                accepted = before.accepted + fresh.size,
                replayed = before.replayed + messages.size - fresh.size,
                lastCaptureAt = fresh.lastOrNull()?.capturedAt ?: before.lastCaptureAt,
            )
        }
        return fresh
    }

    @Synchronized
    fun markIgnored(reason: String?) {
        runCatching {
            change { _, old ->
                when (reason) {
                    "hidden_detail" -> old.copy(hiddenContent = old.hiddenContent + 1)
                    "source_not_whitelisted", "empty_title" -> old.copy(unmatched = old.unmatched + 1)
                    "no_text", "group_summary" -> old.copy(empty = old.empty + 1)
                    else -> old
                }
            }
        }
    }

    @Synchronized
    fun markFailure() {
        current.value = current.value.copy(failures = current.value.failures + 1)
    }

    fun remove(clientMsgIds: Collection<String>) {
        change { sql, before ->
            val ids = clientMsgIds.toSet() - before.localPending
            acknowledge(sql, ids)
            before.copy(items = before.items.filterNot { it.clientMsgId in ids })
        }
    }

    fun clear(): Boolean = runCatching {
            change(clear = true) { sql, before ->
                sql.delete("events", null, null)
                sql.delete("windows", null, null)
                before
            }
            true
        }.getOrDefault(false)

    fun pending(): List<CapturedMessage> = change { _, before -> before }.items

    fun readyForUpload() = change { _, before -> before }.uploadable()

    // Keep action evaluation outside the SQLite transaction. A crash before acknowledgement
    // replays the ID, which PersonalActions checks against the durable todo origins.
    @Synchronized
    fun processLocal(evaluate: (CapturedMessage) -> Unit): Boolean {
        val snapshot = if (loaded && current.value.localPending.isEmpty()) current.value
            else change { _, before -> before }
        if (snapshot.localPending.isEmpty()) return true
        val checked = snapshot.checkedInOrder(evaluate)
        val after = change { _, before -> before.finishLocal(checked) }
        return after.localPending.isEmpty()
    }

    companion object {
        const val MAX_ITEMS = 2000
        const val TTL_MS = 24 * 60 * 60 * 1000L
    }
}
