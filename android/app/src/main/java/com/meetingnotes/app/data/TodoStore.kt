package com.meetingnotes.app.data

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.jsonObject
import java.io.File
import java.time.Instant
import java.util.UUID

class TodoStore(context: Context) {

    private val file = File(context.filesDir, "todos.json")
    private val json = Json {
        ignoreUnknownKeys = true
        prettyPrint = true
        encodeDefaults = true
        explicitNulls = false
    }
    private val patchJson = Json {
        ignoreUnknownKeys = true
        encodeDefaults = false
        explicitNulls = false
    }
    private val _state = MutableStateFlow(load())
    val state: StateFlow<TodoStoreState> = _state.asStateFlow()

    fun snapshot(): TodoStoreState = _state.value

    fun items(): List<TodoItem> = _state.value.items

    fun pendingOps(): List<TodoPendingOp> = _state.value.pendingOps

    fun lastSyncAt(): String? = _state.value.lastSyncAt

    @Synchronized
    fun applySync(page: TodoPage, full: Boolean) {
        val deleted = page.deletedIds.toSet()
        val pendingIds = _state.value.pendingOps.mapNotNull { it.todoId }.toSet()
        val merged = _state.value.items
            .filterNot { it.id in deleted }
            .toMutableList()
        page.items.forEach { incoming ->
            val index = merged.indexOfFirst { it.id == incoming.id }
            when {
                incoming.id in pendingIds -> Unit
                index < 0 -> merged += incoming
                incoming.updatedAt >= merged[index].updatedAt -> merged[index] = incoming
            }
        }
        if (full) {
            val keep = page.items.map { it.id }.toSet() + pendingIds
            merged.retainAll { it.id in keep }
        }
        _state.value = _state.value.copy(
            items = merged,
            lastSyncAt = page.serverTime.ifBlank { _state.value.lastSyncAt },
            pendingOps = _state.value.pendingOps.filterNot { it.todoId in deleted },
            deletedIds = (_state.value.deletedIds + deleted).distinct().takeLast(1000),
        )
        persist()
    }

    @Synchronized
    fun localCreate(
        title: String,
        detail: String = "",
        dueAt: String? = null,
        dueDate: String? = null,
        dueText: String = "",
        duePrecision: String = "none",
        priority: String = "normal",
    ): TodoItem {
        val now = Instant.now().toString()
        val localId = "local_" + UUID.randomUUID().toString().replace("-", "").take(20)
        val item = TodoItem(
            id = localId,
            title = title.trim(),
            detail = detail.trim(),
            dueAt = dueAt,
            dueDate = dueDate,
            dueText = dueText,
            duePrecision = duePrecision,
            priority = priority,
            status = "open",
            createdAt = now,
            updatedAt = now,
        )
        val request = TodoCreateRequest(
            clientTodoId = localId,
            title = item.title,
            detail = item.detail,
            dueAt = dueAt,
            dueDate = dueDate,
            dueText = dueText,
            duePrecision = duePrecision,
            priority = priority,
        )
        val op = TodoPendingOp(
            type = "create",
            todoId = localId,
            body = json.encodeToJsonElement(request).jsonObject,
            queuedAt = now,
        )
        _state.value = _state.value.copy(
            items = _state.value.items + item,
            pendingOps = _state.value.pendingOps + op,
        )
        persist()
        return item
    }

    @Synchronized
    fun localUpdate(id: String, request: TodoUpdateRequest) {
        val current = _state.value.items.firstOrNull { it.id == id } ?: return
        val now = Instant.now().toString()
        val updated = applyUpdate(current, request, now)
        val op = TodoPendingOp(
            type = "update",
            todoId = id,
            body = patchJson.encodeToJsonElement(
                request.copy(clientUpdatedAt = current.updatedAt)
            ).jsonObject,
            queuedAt = now,
        )
        _state.value = _state.value.copy(
            items = _state.value.items.map { if (it.id == id) updated else it },
            pendingOps = _state.value.pendingOps + op,
        )
        persist()
    }

    @Synchronized
    fun localSchedule(
        id: String,
        dueAt: String?,
        dueDate: String?,
        dueText: String,
        duePrecision: String,
        dueInferred: Boolean = false,
    ) {
        val current = _state.value.items.firstOrNull { it.id == id } ?: return
        val now = Instant.now().toString()
        val body = buildJsonObject {
            put("due_at", dueAt?.let { JsonPrimitive(it) } ?: JsonNull)
            put("due_date", dueDate?.let { JsonPrimitive(it) } ?: JsonNull)
            put("due_text", JsonPrimitive(dueText))
            put("due_precision", JsonPrimitive(duePrecision))
            put("due_inferred", JsonPrimitive(dueInferred))
            put("client_updated_at", JsonPrimitive(current.updatedAt))
        }
        val op = TodoPendingOp("update", id, body, now)
        _state.value = _state.value.copy(
            items = _state.value.items.map {
                if (it.id == id) {
                    it.copy(
                        dueAt = dueAt,
                        dueDate = dueDate,
                        dueText = dueText,
                        duePrecision = duePrecision,
                        dueInferred = dueInferred,
                        updatedAt = now,
                    )
                } else {
                    it
                }
            },
            pendingOps = _state.value.pendingOps + op,
        )
        persist()
    }

    @Synchronized
    fun localStatus(id: String, type: String) {
        val current = _state.value.items.firstOrNull { it.id == id } ?: return
        val now = Instant.now().toString()
        val updated = when (type) {
            "complete" -> current.copy(status = "done", completedAt = now, updatedAt = now)
            "reopen" -> current.copy(status = "open", completedAt = null, updatedAt = now)
            "dismiss" -> current.copy(status = "dismissed", updatedAt = now)
            "delete" -> current.copy(deletedAt = now, updatedAt = now)
            else -> return
        }
        val op = TodoPendingOp(type = type, todoId = id, queuedAt = now)
        _state.value = _state.value.copy(
            items = _state.value.items.map { if (it.id == id) updated else it },
            pendingOps = _state.value.pendingOps + op,
        )
        persist()
    }

    @Synchronized
    fun replaceLocalId(localId: String, remote: TodoItem) {
        _state.value = _state.value.copy(
            items = _state.value.items.map {
                when (it.id) {
                    localId -> remote
                    else -> it
                }
            },
            pendingOps = _state.value.pendingOps
                .filterNot { it.todoId == localId && it.type == "create" }
                .map {
                    if (it.todoId == localId) it.copy(todoId = remote.id) else it
                },
        )
        persist()
    }

    @Synchronized
    fun applyServerItem(remote: TodoItem) {
        val index = _state.value.items.indexOfFirst { it.id == remote.id }
        val items = if (index < 0) {
            _state.value.items + remote
        } else {
            _state.value.items.toMutableList().also { it[index] = remote }
        }
        _state.value = _state.value.copy(items = items)
        persist()
    }

    @Synchronized
    fun removeItem(id: String) {
        _state.value = _state.value.copy(
            items = _state.value.items.filterNot { it.id == id },
            pendingOps = _state.value.pendingOps.filterNot { it.todoId == id },
        )
        persist()
    }

    @Synchronized
    fun completePending(op: TodoPendingOp) {
        _state.value = _state.value.copy(
            pendingOps = _state.value.pendingOps.filterNot {
                it.type == op.type && it.todoId == op.todoId && it.queuedAt == op.queuedAt
            }
        )
        persist()
    }

    @Synchronized
    fun invalidateSync() {
        _state.value = _state.value.copy(lastSyncAt = null)
        persist()
    }

    @Synchronized
    fun replaceAll(items: List<TodoItem>) {
        _state.value = _state.value.copy(items = items, pendingOps = emptyList())
        persist()
    }

    @Synchronized
    fun clear() {
        _state.value = TodoStoreState()
        persist()
    }

    private fun applyUpdate(
        item: TodoItem,
        request: TodoUpdateRequest,
        now: String,
    ): TodoItem = item.copy(
        title = request.title ?: item.title,
        detail = request.detail ?: item.detail,
        assignee = request.assignee ?: item.assignee,
        assigneeName = request.assigneeName ?: item.assigneeName,
        forMe = request.forMe ?: item.forMe,
        ownerConfidence = request.ownerConfidence ?: item.ownerConfidence,
        dueAt = request.dueAt ?: item.dueAt,
        dueDate = request.dueDate ?: item.dueDate,
        dueText = request.dueText ?: item.dueText,
        duePrecision = request.duePrecision ?: item.duePrecision,
        dueInferred = request.dueInferred ?: item.dueInferred,
        priority = request.priority ?: item.priority,
        status = request.status ?: item.status,
        evidence = request.evidence ?: item.evidence,
        updatedAt = now,
    )

    private fun load(): TodoStoreState {
        if (!file.isFile) return TodoStoreState()
        return runCatching {
            json.decodeFromString<TodoStoreState>(file.readText())
        }.getOrElse { TodoStoreState() }
    }

    private fun persist() {
        runCatching {
            val temp = File(file.parentFile, file.name + ".tmp")
            temp.writeText(json.encodeToString(_state.value))
            if (!temp.renameTo(file)) {
                file.delete()
                temp.renameTo(file)
            }
        }
    }
}
