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
import java.io.IOException
import java.time.Instant
import java.time.ZoneId
import java.util.UUID
import com.meetingnotes.app.personal.ProminencePlan

internal interface TodoPersistence {
    fun read(): String?
    fun write(value: String)
}

private class AtomicTodoPersistence(private val file: File) : TodoPersistence {
    private val atomic = android.util.AtomicFile(file)
    override fun read(): String? {
        if (!file.exists() && !File(file.path + ".bak").exists()) return null
        return atomic.openRead().use { it.readBytes().decodeToString(throwOnInvalidSequence = true) }
    }
    override fun write(value: String) {
        val stream = atomic.startWrite()
        try {
            stream.write(value.toByteArray(Charsets.UTF_8))
            stream.fd.sync()
            atomic.finishWrite(stream)
        } catch (failure: Exception) {
            atomic.failWrite(stream)
            throw failure
        }
        if (read() != value) throw IOException("Todo atomic write could not be verified")
    }
}

class TodoStore internal constructor(private val persistence: TodoPersistence) {
    constructor(context: Context) : this(AtomicTodoPersistence(File(context.filesDir, "todos.json")))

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
    private val _storageIssue = MutableStateFlow<String?>(null)
    val storageIssue: StateFlow<String?> = _storageIssue.asStateFlow()
    private val _state = MutableStateFlow(load())
    val state: StateFlow<TodoStoreState> = _state.asStateFlow()

    fun snapshot(): TodoStoreState = _state.value

    fun items(): List<TodoItem> = _state.value.items

    fun pendingOps(): List<TodoPendingOp> = _state.value.pendingOps

    fun lastSyncAt(): String? = _state.value.lastSyncAt

    internal fun requireHealthy() {
        _storageIssue.value?.let { throw IOException(it) }
    }

    @Synchronized
    fun applySync(page: TodoPage, full: Boolean) {
        expireProminence()
        val deleted = page.deletedIds.toSet()
        val pendingIds = _state.value.pendingOps.mapNotNull { it.todoId }.toSet()
        val localSources = _state.value.items.filter { it.id in pendingIds && it.id.startsWith("local_") }
            .flatMap { it.sourceClientMsgIds }.toSet()
        val merged = _state.value.items
            .filterNot { it.id in deleted }
            .toMutableList()
        page.items.forEach { incoming ->
            val index = merged.indexOfFirst { it.id == incoming.id }
            when {
                incoming.id in pendingIds -> Unit
                incoming.sourceClientMsgIds.any { it in localSources } -> Unit
                index < 0 -> merged += incoming
                incoming.updatedAt >= merged[index].updatedAt -> merged[index] = incoming.keepOrigin(merged[index])
            }
        }
        if (full) {
            val keep = page.items.map { it.id }.toSet() + pendingIds
            merged.retainAll { it.id in keep }
        }
        commit(_state.value.copy(
            items = merged,
            supportsPhoneActions = page.supportsPhoneActions,
            lastSyncAt = page.serverTime.ifBlank { _state.value.lastSyncAt },
            pendingOps = _state.value.pendingOps.filterNot { it.todoId in deleted },
            deletedIds = (_state.value.deletedIds + deleted).distinct().takeLast(1000),
        ))
        expireProminence()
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
        origin: com.meetingnotes.app.data.chat.CapturedMessage? = null,
        confirmed: Boolean = true,
        ownershipEvidence: String? = null,
        dueTimezone: String? = if (dueDate != null && dueAt == null) ZoneId.systemDefault().id else null,
    ): TodoItem {
        val now = Instant.now().toString()
        val localId = "local_" + UUID.randomUUID().toString().replace("-", "").take(20)
        val item = TodoItem(
            id = localId,
            title = title.trim(),
            detail = detail.trim(),
            dueAt = dueAt,
            dueDate = dueDate,
            dueTimezone = dueTimezone,
            dueText = dueText,
            duePrecision = duePrecision,
            priority = priority,
            status = if (confirmed) "open" else "suggested",
            sourceClientMsgIds = listOfNotNull(origin?.clientMsgId),
            sourceTitle = origin?.title, app = origin?.app,
            originalPostedAt = origin?.postedAt,
            localSenderHash = origin?.sender?.let { com.meetingnotes.app.data.chat.ChatText.hash(it) },
            evidence = origin?.text.orEmpty().take(200),
            assignee = if (confirmed) "me" else "unknown",
            forMe = confirmed,
            ownerConfidence = if (confirmed) 1.0 else 0.4,
            localOwnershipEvidence = ownershipEvidence,
            createdAt = now,
            updatedAt = now,
        )
        val request = TodoCreateRequest(
            clientTodoId = localId,
            sourceClientMsgId = origin?.clientMsgId,
            status = item.status, evidence = item.evidence,
            assignee = item.assignee, forMe = item.forMe, ownerConfidence = item.ownerConfidence,
            title = item.title,
            detail = item.detail,
            dueAt = dueAt,
            dueDate = dueDate,
            dueTimezone = dueTimezone,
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
        commit(_state.value.copy(
            items = _state.value.items + item,
            pendingOps = _state.value.pendingOps + op,
        ))
        return item
    }

    @Synchronized
    fun localUpdate(id: String, request: TodoUpdateRequest) {
        expireProminence()
        val current = _state.value.items.firstOrNull { it.id == id } ?: return
        val now = Instant.now().toString()
        val updated = applyUpdate(current, request, now).copy(manuallyEdited = true)
        val op = TodoPendingOp(
            type = "update",
            todoId = id,
            body = patchJson.encodeToJsonElement(
                request.copy(clientUpdatedAt = current.updatedAt)
            ).jsonObject,
            queuedAt = now,
        )
        commit(_state.value.copy(
            items = _state.value.items.map { if (it.id == id) updated else it },
            pendingOps = _state.value.pendingOps + op,
        ))
    }

    @Synchronized
    fun localSchedule(
        id: String,
        dueAt: String?,
        dueDate: String?,
        dueText: String,
        duePrecision: String,
        dueInferred: Boolean = false,
        sourceClientMsgId: String? = null,
        correction: String? = null,
        correctionAt: String? = null,
        dueTimezone: String? = if (dueDate != null && dueAt == null) ZoneId.systemDefault().id else null,
    ) {
        expireProminence()
        val current = _state.value.items.firstOrNull { it.id == id } ?: return
        val now = Instant.now().toString()
        val body = buildJsonObject {
            if (sourceClientMsgId != null) put("source_client_msg_id", JsonPrimitive(sourceClientMsgId))
            put("due_at", dueAt?.let { JsonPrimitive(it) } ?: JsonNull)
            put("due_date", dueDate?.let { JsonPrimitive(it) } ?: JsonNull)
            put("due_timezone", dueTimezone?.let { JsonPrimitive(it) } ?: JsonNull)
            put("due_text", JsonPrimitive(dueText))
            put("due_precision", JsonPrimitive(duePrecision))
            put("due_inferred", JsonPrimitive(dueInferred))
            put("client_updated_at", JsonPrimitive(current.updatedAt))
        }
        val op = TodoPendingOp("update", id, body, now)
        commit(_state.value.copy(
            items = _state.value.items.map {
                if (it.id == id) {
                    it.copy(
                        dueAt = dueAt,
                        dueDate = dueDate,
                        dueTimezone = dueTimezone,
                        dueText = dueText,
                        duePrecision = duePrecision,
                        sourceClientMsgIds = it.sourceClientMsgIds + listOfNotNull(sourceClientMsgId),
                        manuallyEdited = it.manuallyEdited || sourceClientMsgId == null,
                        latestCorrection = correction?.take(100),
                        lastCorrectionAt = correctionAt,
                        dueInferred = dueInferred,
                        updatedAt = now,
                    )
                } else {
                    it
                }
            },
            pendingOps = _state.value.pendingOps + op,
        ))
    }

    @Synchronized
    fun localStatus(id: String, type: String) {
        val current = _state.value.items.firstOrNull { it.id == id } ?: return
        val now = Instant.now().toString()
        val updated = when (type) {
            "complete" -> current.copy(status = "done", completedAt = now, updatedAt = now,
                prominenceCancelledAt = current.prominenceCancelledAt ?: now)
            "reopen" -> current.copy(status = "open", completedAt = null, updatedAt = now)
            "dismiss" -> current.copy(status = "dismissed", updatedAt = now)
            "delete" -> current.copy(deletedAt = now, updatedAt = now)
            else -> return
        }
        val op = TodoPendingOp(type = type, todoId = id, queuedAt = now)
        commit(_state.value.copy(
            items = _state.value.items.map { if (it.id == id) updated else it },
            pendingOps = _state.value.pendingOps + op,
        ))
    }

    /** Cancelling emphasis never completes or deletes the task. The tombstone is monotonic. */
    @Synchronized
    fun cancelProminence(id: String) {
        val current = _state.value.items.firstOrNull { it.id == id } ?: return
        if (current.prominenceCancelledAt != null || current.prominenceStartedAt == null) return
        commit(_state.value.stopProminence(setOf(id), Instant.now()))
    }

    /** Persist elapsed windows before a later edit or remote revision can extend them. */
    @Synchronized
    fun expireProminence(now: Instant = Instant.now()): Boolean {
        if (_storageIssue.value != null) return false
        val next = _state.value.expiredProminence(now)
        if (next == _state.value) return false
        commit(next)
        return true
    }

    @Synchronized
    fun acknowledge(op: TodoPendingOp, remote: TodoItem) {
        expireProminence()
        commit(snapshot().acknowledged(op, remote))
        expireProminence()
    }

    @Synchronized
    fun applyServerItem(remote: TodoItem) {
        expireProminence()
        val index = _state.value.items.indexOfFirst { it.id == remote.id }
        val items = if (index < 0) {
            _state.value.items + remote
        } else {
            _state.value.items.toMutableList().also { it[index] = remote.keepOrigin(it[index]) }
        }
        commit(_state.value.copy(items = items))
        expireProminence()
    }

    @Synchronized
    fun removeItem(id: String) {
        commit(_state.value.copy(
            items = _state.value.items.filterNot { it.id == id },
            pendingOps = _state.value.pendingOps.filterNot { it.todoId == id },
        ))
    }

    @Synchronized
    fun completePending(op: TodoPendingOp) {
        commit(_state.value.copy(
            pendingOps = _state.value.pendingOps.filterNot {
                it.type == op.type && it.todoId == op.todoId && it.queuedAt == op.queuedAt
            }
        ))
    }

    @Synchronized
    fun invalidateSync() {
        commit(_state.value.copy(lastSyncAt = null))
    }

    @Synchronized
    fun replaceAll(items: List<TodoItem>) {
        commit(_state.value.copy(items = items, pendingOps = emptyList()))
    }

    @Synchronized
    fun clear() {
        commit(TodoStoreState())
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
        dueTimezone = request.dueTimezone ?: item.dueTimezone,
        dueText = request.dueText ?: item.dueText,
        duePrecision = request.duePrecision ?: item.duePrecision,
        dueInferred = request.dueInferred ?: item.dueInferred,
        priority = request.priority ?: item.priority,
        status = request.status ?: item.status,
        evidence = request.evidence ?: item.evidence,
        prominenceCancelledAt = item.prominenceCancelledAt ?: request.prominenceCancelledAt,
        updatedAt = now,
    )

    private fun load(): TodoStoreState {
        return try {
            persistence.read()?.let { raw ->
                json.decodeFromString<TodoStoreState>(raw).also {
                    check(it.version == 1 && it.items.all { item -> item.id.isNotBlank() } &&
                        it.items.map { item -> item.id }.distinct().size == it.items.size)
                }
            } ?: TodoStoreState()
        } catch (_: Exception) {
            _storageIssue.value = "待办文件无法读取或已损坏，已保留原文件。本机待办写入与同步已暂停，请恢复文件后重启应用。"
            TodoStoreState() // An unavailable view only; requireHealthy prevents saving it.
        }
    }

    private fun commit(next: TodoStoreState) {
        requireHealthy()
        if (next == _state.value) return
        try {
            persistence.write(json.encodeToString(next))
            _state.value = next
        } catch (e: Exception) {
            val message = "待办保存未能确认，已停止后续覆盖。本机待办写入与同步已暂停，请检查存储后重启应用。"
            _storageIssue.value = message
            throw IOException(message, e)
        }
    }
}

/** One monotonic stop marker covers dismissal, completion, and natural expiry. */
internal fun TodoStoreState.stopProminence(ids: Set<String>, now: Instant): TodoStoreState {
    val stamp = now.toString()
    val stopped = items.filter { it.id in ids && it.prominenceStartedAt != null && it.prominenceCancelledAt == null }
    if (stopped.isEmpty()) return this
    val byId = stopped.associateBy { it.id }
    return copy(
        items = items.map { if (it.id in byId) it.copy(prominenceCancelledAt = stamp, updatedAt = stamp) else it },
        pendingOps = pendingOps + stopped.map { item ->
            TodoPendingOp("update", item.id, buildJsonObject {
                put("prominence_cancelled_at", JsonPrimitive(stamp))
                put("client_updated_at", JsonPrimitive(item.updatedAt))
            }, stamp)
        },
    )
}

internal fun TodoStoreState.expiredProminence(
    now: Instant, zone: ZoneId = ZoneId.systemDefault(),
): TodoStoreState = stopProminence(items.filter { ProminencePlan.expired(it, now, zone) }.map { it.id }.toSet(), now)

private fun TodoItem.keepOrigin(local: TodoItem) = copy(
    sourceClientMsgIds = sourceClientMsgIds.ifEmpty { local.sourceClientMsgIds },
    sourceTitle = sourceTitle ?: local.sourceTitle, app = app ?: local.app,
    localSenderHash = local.localSenderHash, reminderKey = local.reminderKey,
    manuallyEdited = local.manuallyEdited, originalPostedAt = local.originalPostedAt,
    localOwnershipEvidence = local.localOwnershipEvidence,
    dueTimezone = dueTimezone ?: local.dueTimezone.takeIf { dueAt == local.dueAt && dueDate == local.dueDate },
    lastCorrectionAt = local.lastCorrectionAt,
    prominenceStartedAt = prominenceStartedAt ?: local.prominenceStartedAt,
    prominenceCancelledAt = prominenceCancelledAt ?: local.prominenceCancelledAt,
    latestCorrection = local.latestCorrection.takeIf { dueAt != null && runCatching {
        Instant.parse(dueAt) == Instant.parse(local.dueAt)
    }.getOrDefault(false) },
)

// Keep phone edits visible until the last queued change has been acknowledged.
internal fun TodoStoreState.acknowledged(op: TodoPendingOp, remote: TodoItem): TodoStoreState {
    val old = items.find { it.id == op.todoId } ?: return this
    val pending = pendingOps.filterNot { it == op }.map {
        if (it.todoId == op.todoId) it.copy(todoId = remote.id) else it
    }.toMutableList()
    val next = pending.indexOfFirst { it.todoId == remote.id }
    if (next >= 0 && pending[next].type == "update") {
        val edit = pending[next]
        pending[next] = edit.copy(body = JsonObject(edit.body.orEmpty() +
            ("client_updated_at" to JsonPrimitive(remote.updatedAt))))
    }
    val merged = if (next >= 0) old.copy(id = remote.id) else remote.keepOrigin(old)
    return copy(
        items = items.filterNot { it.id == old.id || it.id == remote.id } + merged,
        pendingOps = pending,
    )
}
