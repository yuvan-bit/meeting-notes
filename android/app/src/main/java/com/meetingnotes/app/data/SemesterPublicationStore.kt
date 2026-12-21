package com.meetingnotes.app.data

import android.util.AtomicFile
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.security.MessageDigest

class SemesterPublicationStoreException : IllegalArgumentException("整学期发布队列格式或操作无效，原资料已保留")
class SemesterPublicationSlotOccupiedException : IllegalStateException("已有待发布学期，请先完成或明确弃用")
class SemesterPublicationStorageUnavailableException : IOException("无法确认发布队列是否已保存，请重新打开后核对")

// Pending request (2 MiB), prior success request (2 MiB), receipt (4 MiB),
// plus envelope/escaping headroom. These are independent local staging limits.
internal const val SEMESTER_PUBLICATION_MAX_STATE_BYTES = 12 * 1024 * 1024
internal const val SEMESTER_PUBLICATION_MAX_RECEIPT_BYTES = 4 * 1024 * 1024

/** One shared instance per file; invalid UTF-8 is corruption, never an empty queue. */
class AtomicSemesterPublicationPersistence(file: File) : PersonalSyncPersistence {
    private val atomic = AtomicFile(file)
    private val backup = File(file.path + ".bak")

    @Synchronized
    override fun read(): String? {
        if (!atomic.baseFile.exists() && !backup.exists()) return null
        val bytes = atomic.openRead().use { input ->
            val collected = ByteArrayOutputStream()
            val buffer = ByteArray(8192)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                if (count > SEMESTER_PUBLICATION_MAX_STATE_BYTES - collected.size()) {
                    throw SemesterPublicationStoreException()
                }
                collected.write(buffer, 0, count)
            }
            collected.toByteArray()
        }
        return try {
            Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString()
        } catch (_: CharacterCodingException) {
            throw SemesterPublicationStoreException()
        }
    }

    @Synchronized
    override fun write(value: String) {
        if (value.length > SEMESTER_PUBLICATION_MAX_STATE_BYTES) throw SemesterPublicationStoreException()
        val bytes = value.toByteArray(Charsets.UTF_8)
        if (bytes.size > SEMESTER_PUBLICATION_MAX_STATE_BYTES) throw SemesterPublicationStoreException()
        val output = atomic.startWrite()
        var finished = false
        try {
            output.write(bytes)
            // AtomicFile can log a failed sync/rename instead of throwing. Check both.
            output.fd.sync()
            atomic.finishWrite(output)
            finished = true
            if (read() != value) throw SemesterPublicationStorageUnavailableException()
        } catch (error: Exception) {
            if (!finished) atomic.failWrite(output)
            throw error
        }
    }
}

@Serializable
data class SemesterPublicationPending(
    val slotSequence: Long,
    val semesterId: String,
    val sourceGeneration: Long,
    val operation: SemesterPublicationOperation,
    val requestSha256: String,
)

@Serializable
data class SemesterPublicationSuccess(
    val pending: SemesterPublicationPending,
    val receipt: SemesterPublicationReceipt,
)

@Serializable
data class SemesterPublicationState(
    val version: Int = 1,
    val ownerScope: String,
    val slotSequence: Long = 0,
    val pending: SemesterPublicationPending? = null,
    val conflict: SemesterPublicationConflict? = null,
    val rejectedStatus: Int? = null,
    val authenticationPaused: Boolean = false,
    val lastSuccess: SemesterPublicationSuccess? = null,
)

/**
 * Independent confirmed staging, not a repository transaction or an adopted timetable.
 * A file has one Store instance per process. A possibly committed failed write makes
 * that instance unusable until reopened, so stale memory can never overwrite disk.
 */
class SemesterPublicationStore(
    private val persistence: PersonalSyncPersistence,
    val ownerScope: String,
) {
    private val json = Json { encodeDefaults = true; explicitNulls = true }
    internal val syncMutex = Mutex()
    private var unavailable = false
    private var state: SemesterPublicationState

    init {
        checkStore(ownerScope.isNotBlank())
        val saved = persistence.read() // Ordinary storage I/O remains an I/O error.
        state = if (saved == null) SemesterPublicationState(ownerScope = ownerScope) else decode(saved)
        validate(state)
    }

    @Synchronized
    fun snapshot(): SemesterPublicationState {
        available()
        return decode(json.encodeToString(state))
    }

    /** sourceGeneration must come from an already committed repository snapshot. */
    @Synchronized
    fun enqueueConfirmed(
        semesterId: String, sourceGeneration: Long, operation: SemesterPublicationOperation, confirmed: Boolean,
    ): SemesterPublicationPending {
        available()
        checkStore(confirmed)
        if (state.pending != null) throw SemesterPublicationSlotOccupiedException()
        checkStore(sourceGeneration in 1..PERSONAL_SYNC_MAX_REVISION)
        checkStore(state.slotSequence < PERSONAL_SYNC_MAX_REVISION)
        val frozen = freezeOperation(operation, semesterId)
        val pending = SemesterPublicationPending(state.slotSequence + 1, semesterId, sourceGeneration,
            frozen, requestHash(semesterId, frozen))
        commit(state.copy(slotSequence = pending.slotSequence, pending = pending, conflict = null,
            rejectedStatus = null, authenticationPaused = false))
        return snapshot().pending!!
    }

    /** The caller confirms the exact displayed slot, never a newer replacement. */
    @Synchronized
    fun discardConfirmed(expected: SemesterPublicationPending, confirmed: Boolean): Boolean {
        available()
        checkStore(confirmed)
        if (state.pending != expected) return false
        commit(state.copy(pending = null, conflict = null, rejectedStatus = null, authenticationPaused = false))
        return true
    }

    @Synchronized
    internal fun nextPending(): SemesterPublicationPending? {
        val value = snapshot()
        if (value.authenticationPaused || value.conflict != null || value.rejectedStatus != null) return null
        return value.pending
    }

    @Synchronized
    internal fun acknowledge(expected: SemesterPublicationPending, receipt: SemesterPublicationReceipt): Boolean {
        available()
        if (state.pending != expected) return false
        validateReceipt(expected, receipt)
        commit(state.copy(pending = null, conflict = null, rejectedStatus = null, authenticationPaused = false,
            lastSuccess = SemesterPublicationSuccess(expected, receipt)))
        return true
    }

    @Synchronized
    internal fun recordConflict(expected: SemesterPublicationPending, conflict: SemesterPublicationConflict): Boolean {
        available()
        if (state.pending != expected) return false
        validateConflict(expected, conflict)
        commit(state.copy(conflict = conflict))
        return true
    }

    @Synchronized
    internal fun recordRejected(expected: SemesterPublicationPending, status: Int): Boolean {
        available()
        if (state.pending != expected) return false
        checkStore(status in rejectedStatuses)
        commit(state.copy(rejectedStatus = status))
        return true
    }

    @Synchronized
    internal fun pauseAuthentication(expected: SemesterPublicationPending): Boolean {
        available()
        if (state.pending != expected) return false
        commit(state.copy(authenticationPaused = true))
        return true
    }

    @Synchronized
    internal fun resumeAuthenticationConfirmed(expected: SemesterPublicationPending, confirmed: Boolean): Boolean {
        available()
        checkStore(confirmed)
        if (state.pending != expected) return false
        commit(state.copy(authenticationPaused = false))
        return true
    }

    private fun freezeOperation(value: SemesterPublicationOperation, semesterId: String): SemesterPublicationOperation = try {
        value.validate(semesterId)
        val text = json.encodeToString(value)
        checkStore(text.toByteArray(Charsets.UTF_8).size <= SEMESTER_PUBLICATION_MAX_REQUEST_BYTES)
        json.decodeFromString<SemesterPublicationOperation>(text).also { it.validate(semesterId) }
    } catch (_: IllegalArgumentException) {
        throw SemesterPublicationStoreException()
    }

    private fun requestHash(semesterId: String, operation: SemesterPublicationOperation): String =
        MessageDigest.getInstance("SHA-256").digest((semesterId + "\n" + json.encodeToString(operation))
            .toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }

    private fun validatePending(value: SemesterPublicationPending) {
        checkStore(value.slotSequence in 1..PERSONAL_SYNC_MAX_REVISION)
        checkStore(value.sourceGeneration in 1..PERSONAL_SYNC_MAX_REVISION)
        freezeOperation(value.operation, value.semesterId)
        checkStore(value.requestSha256 == requestHash(value.semesterId, value.operation))
    }

    private fun validateReceipt(pending: SemesterPublicationPending, receipt: SemesterPublicationReceipt) {
        try {
            checkStore(json.encodeToString(receipt).toByteArray(Charsets.UTF_8).size <= SEMESTER_PUBLICATION_MAX_RECEIPT_BYTES)
            validateSemesterPublicationReceiptFor(pending.semesterId, pending.operation, receipt)
        }
        catch (_: IllegalArgumentException) { throw SemesterPublicationStoreException() }
    }

    private fun validateConflict(pending: SemesterPublicationPending, conflict: SemesterPublicationConflict) {
        try { conflict.validate() } catch (_: IllegalArgumentException) { throw SemesterPublicationStoreException() }
        conflict.current?.let {
            checkStore(it.semesterId == pending.semesterId && conflict.serverRevision == it.revision)
        }
        if (conflict.error == "revision_conflict") {
            checkStore(conflict.serverRevision != null)
            checkStore(conflict.serverRevision != pending.operation.expectedRevision)
            checkStore((conflict.current == null) == (conflict.serverRevision == 0L))
        }
    }

    private fun validate(value: SemesterPublicationState) {
        checkStore(value.version == 1 && value.ownerScope == ownerScope)
        checkStore(value.slotSequence in 0..PERSONAL_SYNC_MAX_REVISION)
        value.pending?.let { validatePending(it); checkStore(it.slotSequence == value.slotSequence) }
        checkStore(value.pending != null || (value.conflict == null && value.rejectedStatus == null && !value.authenticationPaused))
        checkStore(value.conflict == null || value.rejectedStatus == null)
        value.conflict?.let { validateConflict(value.pending!!, it) }
        value.rejectedStatus?.let { checkStore(it in rejectedStatuses) }
        value.lastSuccess?.let {
            validatePending(it.pending)
            checkStore(it.pending.slotSequence <= value.slotSequence)
            checkStore(value.pending == null || it.pending.slotSequence < value.pending.slotSequence)
            validateReceipt(it.pending, it.receipt)
        }
    }

    private fun decode(text: String): SemesterPublicationState = try {
        checkStore(text.length <= SEMESTER_PUBLICATION_MAX_STATE_BYTES)
        checkStore(text.toByteArray(Charsets.UTF_8).size <= SEMESTER_PUBLICATION_MAX_STATE_BYTES)
        json.decodeFromString<SemesterPublicationState>(text)
    } catch (_: IllegalArgumentException) { throw SemesterPublicationStoreException() }

    private fun commit(next: SemesterPublicationState) {
        available()
        val text = json.encodeToString(next)
        val frozen = decode(text)
        validate(frozen)
        try { persistence.write(text) } catch (error: Exception) {
            unavailable = true
            if (error is CancellationException) throw error
            throw SemesterPublicationStorageUnavailableException()
        }
        state = frozen
    }

    private fun available() { if (unavailable) throw SemesterPublicationStorageUnavailableException() }
    private fun checkStore(value: Boolean) { if (!value) throw SemesterPublicationStoreException() }

    companion object { internal val rejectedStatuses = setOf(400, 403, 404, 413, 422) }
}
