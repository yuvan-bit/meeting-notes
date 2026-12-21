package com.meetingnotes.app.data.chat

import android.content.Context
import com.meetingnotes.app.data.ApiClient
import com.meetingnotes.app.data.SettingsStore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.util.UUID

class ChatSourceStore(
    context: Context,
    private val settings: SettingsStore,
) {

    private val file = File(context.filesDir, "chat_sources.json")
    private val json = Json { ignoreUnknownKeys = true; prettyPrint = true }
    private val initialCache = load()
    private val _items = MutableStateFlow(initialCache.items)
    private var remoteSnapshotSyncedAtMs = initialCache.remoteSyncedAtMs
    val items: StateFlow<List<ChatSourceItem>> = _items.asStateFlow()

    fun snapshot(): List<ChatSourceItem> = _items.value

    /**
     * A cached server source ID is safe for responsibility rules only for a bounded
     * period after the last successful source-directory refresh. The source remains
     * usable for notification whitelisting after that period, but its server identity
     * is withheld until the directory is refreshed again.
     */
    fun hasFreshRemoteSnapshot(nowMs: Long = System.currentTimeMillis()): Boolean {
        return isRemoteSourceSnapshotFresh(remoteSnapshotSyncedAtMs, nowMs, REMOTE_SNAPSHOT_MAX_AGE_MS)
    }

    suspend fun sync(api: ApiClient) {
        val remote = api.listChatSources()
        val merged = mutableListOf<ChatSourceItem>()
        remote.filter { it.provider == "android_notifications" }.forEach { item ->
            if (merged.none { sameKey(it, item) }) merged += item
        }
        _items.value.forEach { local ->
            if (local.id.startsWith("local_") && merged.none { sameKey(it, local) }) {
                merged += local
            }
        }
        val bounded = merged.take(100)
        val syncedAt = System.currentTimeMillis()
        check(persist(bounded, syncedAt)) { "无法安全保存服务器来源快照" }
        _items.value = bounded
        remoteSnapshotSyncedAtMs = syncedAt
        settings.lastSourceSyncAt = syncedAt
    }

    fun addLocal(app: String, title: String, aliases: List<String> = emptyList()): ChatSourceItem {
        val clean = ChatText.normalize(title)
        val existing = _items.value.firstOrNull {
            it.app == app && (ChatText.key(it.title) == ChatText.key(clean) ||
                it.aliases.any { alias -> ChatText.key(alias) == ChatText.key(clean) })
        }
        if (existing != null) return existing
        val item = ChatSourceItem(
            id = "local_" + UUID.randomUUID().toString().take(12),
            app = app,
            title = clean,
            aliases = aliases,
        )
        _items.value = (_items.value + item).take(100)
        persist(_items.value, remoteSnapshotSyncedAtMs)
        return item
    }

    suspend fun addRemote(
        api: ApiClient,
        app: String,
        title: String,
        provider: String = "android_notifications",
    ) {
        val created = api.createChatSource(
            ChatSourceCreate(
                provider = provider,
                app = app,
                title = ChatText.normalize(title),
            )
        )
        val withoutLocal = _items.value.filterNot {
            it.id.startsWith("local_") && sameKey(it, created)
        }
        val updated = (withoutLocal + created).distinctBy { it.id }.take(100)
        check(persist(updated, 0L)) { "无法安全保存服务器来源，请稍后重试" }
        _items.value = updated
        remoteSnapshotSyncedAtMs = 0L
        settings.lastSourceSyncAt = 0L
    }

    fun clear() {
        check(persist(emptyList(), 0L)) { "无法安全清除来源缓存，请稍后重试" }
        _items.value = emptyList()
        remoteSnapshotSyncedAtMs = 0L
    }

    fun updateLocal(app: String, title: String, aliases: List<String>) {
        val item = addLocal(app, title, aliases)
        if (!item.id.startsWith("local_")) return
        _items.value = _items.value.map {
            if (it.id == item.id) it.copy(aliases = aliases) else it
        }
        persist(_items.value, remoteSnapshotSyncedAtMs)
    }

    private fun sameKey(left: ChatSourceItem, right: ChatSourceItem): Boolean =
        left.app == right.app && ChatText.key(left.title) == ChatText.key(right.title)

    private fun load(): ChatSourceCache {
        if (!file.isFile) return ChatSourceCache()
        return runCatching {
            json.decodeFromString<ChatSourceCache>(file.readText()).let { cache ->
                cache.copy(items = cache.items.filter { it.provider == "android_notifications" })
            }
        }.getOrElse { ChatSourceCache() }
    }

    private fun persist(items: List<ChatSourceItem>, syncedAtMs: Long): Boolean = runCatching {
        val temp = File(file.parentFile, "${file.name}.${UUID.randomUUID()}.tmp")
        try {
            FileOutputStream(temp).use { output ->
                output.write(json.encodeToString(ChatSourceCache(items, syncedAtMs)).toByteArray(Charsets.UTF_8))
                output.fd.sync()
            }
            Files.move(temp.toPath(), file.toPath(), ATOMIC_MOVE, REPLACE_EXISTING)
        } finally {
            temp.delete()
        }
    }.isSuccess

    companion object {
        const val REMOTE_SNAPSHOT_MAX_AGE_MS = 6 * 60 * 60_000L
    }
}
