package com.meetingnotes.app.data

import android.util.AtomicFile
import kotlinx.coroutines.sync.Mutex
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import java.io.File
import java.util.UUID

/** A write either persists the entire next state or leaves the previous state readable. */
interface PersonalSyncPersistence {
    fun read(): String?
    fun write(value: String)
}

class AtomicPersonalSyncPersistence(file: File) : PersonalSyncPersistence {
    private val atomic = AtomicFile(file)
    private val backup = File(file.path + ".bak")

    override fun read(): String? {
        if (!atomic.baseFile.exists() && !backup.exists()) return null
        return atomic.openRead().bufferedReader(Charsets.UTF_8).use { it.readText() }
    }

    override fun write(value: String) {
        val output = atomic.startWrite()
        try {
            output.write(value.toByteArray(Charsets.UTF_8))
            atomic.finishWrite(output)
        } catch (error: Exception) {
            atomic.failWrite(output)
            throw error
        }
    }
}

@Serializable
data class PersonalSyncLocal(
    val kind: String,
    val objectId: String,
    val generation: Long,
    val baseRevision: Long,
    val action: String,
    val data: JsonObject?,
    val dirty: Boolean,
)

@Serializable
data class PersonalSyncPending(val operation: PersonalSyncOperation, val generation: Long)

@Serializable
data class PersonalSyncSavedConflict(
    val operation: PersonalSyncOperation,
    val local: PersonalSyncLocal,
    val remote: PersonalSyncConflict,
)

@Serializable
data class PersonalSyncRejected(val operationId: String, val statusCode: Int)

@Serializable
data class PersonalSyncPullRound(
    val since: Long,
    val watermark: Long,
    val nextCursor: String,
    val lastRevision: Long,
    val kindScope: String? = null,
)

@Serializable
data class PersonalSyncState(
    val version: Int = 1,
    val ownerScope: String,
    val kindScope: String? = null,
    val checkpoint: Long = 0,
    val round: PersonalSyncPullRound? = null,
    val shadow: List<PersonalSyncItem> = emptyList(),
    val local: List<PersonalSyncLocal> = emptyList(),
    val pending: List<PersonalSyncPending> = emptyList(),
    val conflicts: List<PersonalSyncSavedConflict> = emptyList(),
    val rejected: List<PersonalSyncRejected> = emptyList(),
    val pausedReason: String? = null,
)

/**
 * Independent sync state, never a projection into the accepted local timetable.
 * One instance per app owns the file. No credentials or unconfirmed imports enter it.
 */
class PersonalSyncStore(
    private val persistence: PersonalSyncPersistence,
    val ownerScope: String,
    private val newOperationId: () -> String = { UUID.randomUUID().toString() },
) {
    private val json = Json { encodeDefaults = true; explicitNulls = true }
    internal val syncMutex = Mutex()
    private var state: PersonalSyncState

    init {
        require(ownerScope.isNotBlank())
        state = persistence.read()?.let { json.decodeFromString<PersonalSyncState>(it) }
            ?: PersonalSyncState(ownerScope = ownerScope)
        validate(state) // A corrupt or foreign file never becomes an empty queue.
    }

    @Synchronized
    fun snapshot(): PersonalSyncState = copyOf(state)

    /** Binds a store to one feed before any network request can advance its checkpoint. */
    @Synchronized
    internal fun bindScope(kind: String?) {
        require(kind == null || kind in SUPPORTED_KINDS) { "同步对象范围无效" }
        if (state.kindScope == kind) return
        require(state.kindScope == null && kind != null && state.checkpoint == 0L && state.round == null &&
            state.shadow.isEmpty() && state.local.isEmpty() && state.pending.isEmpty() &&
            state.conflicts.isEmpty() && state.rejected.isEmpty() && state.pausedReason == null) {
            "已有同步进度不能切换对象范围"
        }
        commit(state.copy(kindScope = kind))
    }

    /** Confirmation is a required call-site decision, never a default on an import. */
    @Synchronized
    fun editConfirmed(kind: String, objectId: String, data: JsonObject, confirmed: Boolean) {
        require(confirmed) { "须先确认资料再同步" }
        val old = state.local.find { it.matches(kind, objectId) }
        val shadow = state.shadow.find { it.matches(kind, objectId) }
        val restoring = old?.action == "restore" && old.dirty && state.pending.any {
            it.operation.matches(kind, objectId) && it.operation.action == "restore"
        }
        require((shadow?.deletedAt == null || restoring) && old?.action != "delete") { "已删除资料须明确选择恢复" }
        edit(kind, objectId, if (restoring) "restore" else "upsert", data)
    }

    @Synchronized
    fun deleteConfirmed(kind: String, objectId: String, confirmed: Boolean) {
        require(confirmed) { "须先确认删除" }
        edit(kind, objectId, "delete", null)
    }

    /** An explicit restore is allowed only from a known tombstone. */
    @Synchronized
    fun restoreConfirmed(kind: String, objectId: String, data: JsonObject, confirmed: Boolean) {
        require(confirmed) { "须先确认恢复" }
        val shadow = state.shadow.find { it.matches(kind, objectId) }
        require(shadow?.deletedAt != null) { "尚无可确认恢复的墓碑" }
        require(state.pending.none { it.operation.matches(kind, objectId) }) { "先处理待同步操作" }
        require(state.conflicts.none { it.operation.matches(kind, objectId) }) { "先解决同步冲突" }
        edit(kind, objectId, "restore", data)
    }

    private fun edit(kind: String, objectId: String, action: String, data: JsonObject?) {
        val old = state.local.find { it.matches(kind, objectId) }
        val revision = old?.baseRevision ?: state.shadow.find { it.matches(kind, objectId) }?.revision ?: 0
        val generation = Math.addExact(old?.generation ?: 0, 1L)
        val local = PersonalSyncLocal(kind, objectId, generation, revision, action, data, true)
        val existing = state.pending.any { it.operation.matches(kind, objectId) } ||
            state.conflicts.any { it.operation.matches(kind, objectId) }
        val pending = if (existing) state.pending else state.pending + pending(local)
        // A newer generation waits behind the immutable request already in flight.
        commit(state.copy(local = state.local.replace(local) { it.matches(kind, objectId) }, pending = pending))
    }

    @Synchronized
    internal fun nextPending(): PersonalSyncPending? {
        if (state.pausedReason != null) return null
        val next = state.pending.firstOrNull { op ->
            state.conflicts.none { it.operation.matches(op.operation.kind, op.operation.objectId) } &&
                state.rejected.none { it.operationId == op.operation.operationId }
        }
        return next?.let { json.decodeFromString(json.encodeToString(it)) }
    }

    @Synchronized
    internal fun acknowledge(sent: PersonalSyncPending, receipt: PersonalSyncReceipt) {
        receipt.validate()
        require(receipt.item.matches(sent.operation.kind, sent.operation.objectId))
        val current = state.pending.find { it.operation.operationId == sent.operation.operationId } ?: return
        require(current == sent)
        val item = receipt.item
        val old = state.local.single { it.matches(item.kind, item.objectId) }
        val nextShadow = mergedShadow(state.shadow, item)
        val known = nextShadow.single { it.matches(item.kind, item.objectId) }
        val newerEdit = old.generation > sent.generation
        var nextPending = state.pending.filterNot { it == sent }
        val nextLocal = if (newerEdit) {
            // Only this exact acknowledged predecessor may supply the new base.
            // A newer remote shadow does not silently rebase a local edit.
            val updated = old.copy(baseRevision = item.revision,
                action = if (old.action == "restore") "upsert" else old.action)
            nextPending = nextPending + pending(updated)
            updated
        } else {
            cleanLocal(known, old.generation)
        }
        commit(state.copy(shadow = nextShadow, pending = nextPending,
            local = state.local.replace(nextLocal) { it.matches(item.kind, item.objectId) }))
    }

    @Synchronized
    internal fun recordConflict(sent: PersonalSyncPending, conflict: PersonalSyncConflict) {
        conflict.validate()
        val current = state.pending.find { it.operation.operationId == sent.operation.operationId } ?: return
        require(current == sent)
        conflict.current?.let { require(it.matches(sent.operation.kind, sent.operation.objectId)) }
        val local = state.local.single { it.matches(sent.operation.kind, sent.operation.objectId) }
        val saved = PersonalSyncSavedConflict(sent.operation, local, conflict)
        val shadow = conflict.current?.let { mergedShadow(state.shadow, it) } ?: state.shadow
        // The failed immutable operation and both sides survive process restart.
        commit(state.copy(shadow = shadow, conflicts = state.conflicts + saved))
    }

    @Synchronized
    internal fun recordRejected(sent: PersonalSyncPending, statusCode: Int) {
        require(statusCode in setOf(400, 403, 422))
        val current = state.pending.find { it.operation.operationId == sent.operation.operationId } ?: return
        require(current == sent)
        commit(state.copy(rejected = state.rejected.filterNot { it.operationId == sent.operation.operationId } +
            PersonalSyncRejected(sent.operation.operationId, statusCode)))
    }

    /** User resolves against the latest known server object; an entirely new operation is created. */
    @Synchronized
    fun keepLocalConfirmed(kind: String, objectId: String, restore: Boolean, confirmed: Boolean) {
        require(confirmed)
        val oldPending = state.pending.single { it.operation.matches(kind, objectId) }
        require(state.conflicts.any { it.operation.matches(kind, objectId) } ||
            state.rejected.any { it.operationId == oldPending.operation.operationId })
        val remote = state.shadow.find { it.matches(kind, objectId) }
        val old = state.local.single { it.matches(kind, objectId) }
        require(old.action == "delete" || (remote?.deletedAt != null) == restore) { "恢复须明确确认墓碑" }
        val local = old.copy(baseRevision = remote?.revision ?: 0,
            generation = Math.addExact(old.generation, 1L),
            action = if (old.action == "delete") "delete" else if (restore) "restore" else "upsert")
        commit(state.copy(local = state.local.replace(local) { it.matches(kind, objectId) },
            pending = state.pending.filterNot { it.operation.matches(kind, objectId) } + pending(local),
            conflicts = state.conflicts.filterNot { it.operation.matches(kind, objectId) },
            rejected = state.rejected.filterNot { it.operationId == oldPending.operation.operationId }))
    }

    /**
     * Resolve a saved conflict/rejection with a user-previewed replacement payload.
     * The new immutable operation is based on the newest known remote revision.
     */
    @Synchronized
    fun resolveWithConfirmed(
        kind: String,
        objectId: String,
        data: JsonObject,
        restore: Boolean,
        confirmed: Boolean,
    ) {
        require(confirmed) { "须先预览并确认完整资料" }
        val failed = state.pending.single { it.operation.matches(kind, objectId) }
        require(state.conflicts.any { it.operation.matches(kind, objectId) } ||
            state.rejected.any { it.operationId == failed.operation.operationId }) { "没有待解决的同步冲突" }
        val remote = state.shadow.find { it.matches(kind, objectId) }
        val isDeleted = remote?.deletedAt != null
        require(restore == isDeleted) { "恢复选择与服务器删除状态不符，请重新预览" }
        val old = state.local.single { it.matches(kind, objectId) }
        val local = PersonalSyncLocal(
            kind = kind,
            objectId = objectId,
            generation = Math.addExact(old.generation, 1L),
            baseRevision = remote?.revision ?: 0L,
            action = if (restore) "restore" else "upsert",
            data = data,
            dirty = true,
        )
        val nextPending = pending(local)
        commit(state.copy(
            local = state.local.replace(local) { it.matches(kind, objectId) },
            pending = state.pending.filterNot { it.operation.matches(kind, objectId) } + nextPending,
            conflicts = state.conflicts.filterNot { it.operation.matches(kind, objectId) },
            rejected = state.rejected.filterNot { it.operationId == failed.operation.operationId },
        ))
    }

    @Synchronized
    fun acceptRemoteConfirmed(kind: String, objectId: String, confirmed: Boolean) {
        require(confirmed)
        val blockedPending = state.pending.filter { it.operation.matches(kind, objectId) }
        require(state.conflicts.any { it.operation.matches(kind, objectId) } ||
            blockedPending.any { pending -> state.rejected.any { it.operationId == pending.operation.operationId } })
        val remote = state.shadow.find { it.matches(kind, objectId) }
            ?: error("尚无可接受的远端对象")
        val old = state.local.single { it.matches(kind, objectId) }
        val local = cleanLocal(remote, Math.addExact(old.generation, 1L))
        commit(state.copy(local = state.local.replace(local) { it.matches(kind, objectId) },
            pending = state.pending.filterNot { it.operation.matches(kind, objectId) },
            conflicts = state.conflicts.filterNot { it.operation.matches(kind, objectId) },
            rejected = state.rejected.filterNot { rejected -> blockedPending.any {
                it.operation.operationId == rejected.operationId
            } }))
    }

    @Synchronized
    internal fun applyPage(expected: PersonalSyncPullRound?, since: Long, page: PersonalSyncPage) {
        require(state.round == expected && state.checkpoint == since) { "同步分页已改变" }
        page.validate(since, state.kindScope)
        if (expected != null) {
            require(expected.since == since && expected.watermark == page.serverRevision &&
                expected.kindScope == state.kindScope)
            require(page.items.all { it.revision > expected.lastRevision }) { "页面修订倒退" }
            require(page.nextCursor == null || page.nextCursor != expected.nextCursor) { "分页游标未推进" }
        }
        var shadow = state.shadow
        var local = state.local
        for (item in page.items) {
            shadow = mergedShadow(shadow, item)
            val known = shadow.single { it.matches(item.kind, item.objectId) }
            val old = local.find { it.matches(item.kind, item.objectId) }
            if (old?.dirty != true) {
                val updated = cleanLocal(known, old?.generation ?: 0)
                local = local.replace(updated) { it.matches(item.kind, item.objectId) }
            }
        }
        val round = page.nextCursor?.let { PersonalSyncPullRound(since, page.serverRevision, it,
            page.items.lastOrNull()?.revision ?: expected?.lastRevision ?: since, state.kindScope) }
        commit(state.copy(shadow = shadow, local = local, round = round,
            checkpoint = page.checkpointRevision ?: since))
    }

    @Synchronized
    internal fun pause(reason: String) {
        require(reason in setOf("authentication", "baseline"))
        commit(state.copy(pausedReason = reason))
    }

    /** Pairing must be current before the caller resumes after a 401. */
    @Synchronized
    fun resumeAfterAuthentication() {
        require(state.pausedReason != "baseline") { "服务器同步基线需单独核对" }
        commit(state.copy(pausedReason = null))
    }

    private fun pending(local: PersonalSyncLocal): PersonalSyncPending {
        val id = newOperationId()
        require(state.pending.none { it.operation.operationId == id } &&
            state.conflicts.none { it.operation.operationId == id }) { "重复的操作编号" }
        return PersonalSyncPending(PersonalSyncOperation(operationId = id, kind = local.kind,
            objectId = local.objectId, action = local.action, baseRevision = local.baseRevision,
            confirmed = true, data = local.data).validate(), local.generation)
    }

    private fun cleanLocal(item: PersonalSyncItem, generation: Long) = PersonalSyncLocal(
        item.kind, item.objectId, generation, item.revision,
        if (item.deletedAt != null) "delete" else "upsert", item.data, false)

    private fun mergedShadow(items: List<PersonalSyncItem>, item: PersonalSyncItem): List<PersonalSyncItem> {
        item.validate()
        val old = items.find { it.matches(item.kind, item.objectId) }
        if (old != null && old.revision == item.revision) require(old == item) { "相同修订包含不同资料" }
        return if (old == null || item.revision > old.revision) items.replace(item) {
            it.matches(item.kind, item.objectId)
        } else items
    }

    private fun validate(value: PersonalSyncState) {
        require(value.version == 1 && value.ownerScope == ownerScope) { "同步资料归属不符或格式无效" }
        require(value.kindScope == null || value.kindScope in SUPPORTED_KINDS)
        require(value.checkpoint in 0..9_007_199_254_740_991L)
        require(value.pausedReason == null || value.pausedReason in setOf("authentication", "baseline"))
        require(value.shadow.distinctBy { it.kind to it.objectId }.size == value.shadow.size)
        require(value.local.distinctBy { it.kind to it.objectId }.size == value.local.size)
        require(value.pending.distinctBy { it.operation.kind to it.operation.objectId }.size == value.pending.size)
        require(value.pending.distinctBy { it.operation.operationId }.size == value.pending.size)
        require(value.conflicts.distinctBy { it.operation.kind to it.operation.objectId }.size == value.conflicts.size)
        require(value.rejected.distinctBy { it.operationId }.size == value.rejected.size)
        value.shadow.forEach { it.validate() }
        value.kindScope?.let { kind ->
            require(value.shadow.all { it.kind == kind })
            require(value.local.all { it.kind == kind })
            require(value.pending.all { it.operation.kind == kind })
            require(value.conflicts.all { it.operation.kind == kind })
        }
        value.local.forEach { local ->
            require(local.generation >= 0)
            PersonalSyncOperation(operationId = "validate", objectId = local.objectId, kind = local.kind,
                action = local.action, baseRevision = local.baseRevision, confirmed = true, data = local.data).validate()
            if (local.dirty) require(value.pending.any { it.operation.matches(local.kind, local.objectId) })
        }
        value.pending.forEach { op ->
            op.operation.validate()
            val local = value.local.single { it.matches(op.operation.kind, op.operation.objectId) }
            require(local.dirty && op.generation in 1..local.generation)
        }
        value.conflicts.forEach { conflict ->
            conflict.remote.validate()
            require(value.pending.any { it.operation == conflict.operation })
            require(conflict.local.matches(conflict.operation.kind, conflict.operation.objectId))
        }
        value.rejected.forEach { failure ->
            require(failure.statusCode in setOf(400, 403, 422))
            require(value.pending.any { it.operation.operationId == failure.operationId })
        }
        value.round?.let {
            require(it.since == value.checkpoint && it.watermark >= it.lastRevision &&
                it.lastRevision > it.since && it.nextCursor.isNotBlank() && it.kindScope == value.kindScope)
        }
    }

    private fun copyOf(value: PersonalSyncState): PersonalSyncState = json.decodeFromString(json.encodeToString(value))

    private fun commit(next: PersonalSyncState) {
        val text = json.encodeToString(next)
        val frozen = json.decodeFromString<PersonalSyncState>(text)
        validate(frozen)
        persistence.write(text)
        state = frozen
    }

    private companion object {
        val SUPPORTED_KINDS = setOf("semester", "course", "lesson", "profile", "source_profile")
    }
}

private fun PersonalSyncLocal.matches(kind: String, id: String) = this.kind == kind && objectId == id
private fun PersonalSyncItem.matches(kind: String, id: String) = this.kind == kind && objectId == id
private fun PersonalSyncOperation.matches(kind: String, id: String) = this.kind == kind && objectId == id
private fun <T> List<T>.replace(value: T, predicate: (T) -> Boolean): List<T> = filterNot(predicate) + value
