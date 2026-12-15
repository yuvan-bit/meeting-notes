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
import java.util.UUID

class ChatSourceStore(
    context: Context,
    private val settings: SettingsStore,
) {

    private val file = File(context.filesDir, "chat_sources.json")
    private val json = Json { ignoreUnknownKeys = true; prettyPrint = true }
    private val _items = MutableStateFlow(load())
    val items: StateFlow<List<ChatSourceItem>> = _items.asStateFlow()

    fun snapshot(): List<ChatSourceItem> = _items.value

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
        _items.value = merged.take(100)
        persist()
        settings.lastSourceSyncAt = System.currentTimeMillis()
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
        persist()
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
        _items.value = (withoutLocal + created).distinctBy { it.id }.take(100)
        persist()
    }

    fun clear() {
        _items.value = emptyList()
        persist()
    }

    fun updateLocal(app: String, title: String, aliases: List<String>) {
        val item = addLocal(app, title, aliases)
        _items.value = _items.value.map {
            if (it.id == item.id) it.copy(aliases = aliases) else it
        }
        persist()
    }

    private fun sameKey(left: ChatSourceItem, right: ChatSourceItem): Boolean =
        left.app == right.app && ChatText.key(left.title) == ChatText.key(right.title)

    private fun load(): List<ChatSourceItem> {
        if (!file.isFile) return emptyList()
        return runCatching {
            json.decodeFromString<ChatSourceList>(file.readText()).items.filter { it.provider == "android_notifications" }
        }.getOrElse { emptyList() }
    }

    private fun persist() {
        runCatching {
            val temp = File(file.parentFile, file.name + ".tmp")
            temp.writeText(json.encodeToString(ChatSourceList(_items.value)))
            if (!temp.renameTo(file)) {
                file.delete()
                temp.renameTo(file)
            }
        }
    }
}
