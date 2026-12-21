package com.meetingnotes.app.personal

import android.util.AtomicFile
import com.meetingnotes.app.data.SettingsStore
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.util.concurrent.CancellationException
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

internal class PersonalProfileSessionChangedException : IllegalStateException("连接状态已变化，请重新进入本人档案")
internal class PersonalProfileOwnerMismatchException : IllegalStateException("本机档案资料归属不符，原资料已保留")
internal class PersonalProfileGenerationMismatchException : IllegalStateException("本人档案已变化，请重新预览后确认")
internal class PersonalProfileStateException : IllegalArgumentException("本人档案状态格式无效，原资料已保留")
internal class PersonalProfileStorageUnavailableException : IOException(
    "无法确认本人档案是否已保存；本次会话已停用，请重启应用后核对",
)

/** Pairing/unpairing and profile operations share this owner lock before the storage lock. */
internal interface PersonalProfileOwnerAccess {
    fun <T> withCurrentOwner(block: (String) -> T): T
}

internal class SettingsPersonalProfileOwnerAccess(private val settings: SettingsStore) : PersonalProfileOwnerAccess {
    override fun <T> withCurrentOwner(block: (String) -> T): T = synchronized(settings) {
        val owner = settings.localDataOwnerScope
        if (!settings.isPaired || owner.isBlank()) throw PersonalProfileSessionChangedException()
        block(owner)
    }
}

/** Generation and full content must be captured together when the user opens a preview. */
internal data class PersonalProfileView(
    val ownerScope: String,
    val generation: Long,
    val history: PersonalProfileHistory?,
)

@Serializable
private data class PersonalProfileEnvelope(
    val version: Int,
    val ownerScope: String,
    val generation: Long,
    val history: PersonalProfileHistory?,
)

internal interface PersonalProfileStorage {
    /** All adapters to the same file must share a process lock. */
    val lock: Any get() = this
    fun read(): ByteArray?
    fun write(bytes: ByteArray)
}

/**
 * App-private local authority. There is no legacy reader, network client, implicit migration,
 * automatic classification writer or outbox here. Only an explicitly confirmed complete history
 * can replace a displayed view. This CAS also protects manual changes from stale future work.
 * Keep one Store per app process; a failed write disables it even if the disk may have committed.
 */
internal class PersonalProfileStore(
    private val storage: PersonalProfileStorage,
    private val owners: PersonalProfileOwnerAccess,
) {
    private val json = Json { encodeDefaults = true; explicitNulls = true }
    private var unavailable = false

    /** Construction performs no I/O; an absent file is distinct from a persisted clear. */
    fun load(): PersonalProfileView = owners.withCurrentOwner { owner ->
        synchronized(storage.lock) { available(); requireOwner(owner); readView(owner) }
    }

    fun requireCurrent(view: PersonalProfileView): PersonalProfileView = owners.withCurrentOwner { owner ->
        synchronized(storage.lock) { available(); requireCurrentLocked(view, owner) }
    }

    /**
     * No implicit interval closing, history deletion, overlap repair, or source reassignment.
     * The UI must preview the whole candidate, including modifications to previous versions.
     */
    fun replaceConfirmed(
        view: PersonalProfileView, history: PersonalProfileHistory, confirmed: Boolean,
    ): PersonalProfileView = replace(view, history, confirmed)

    /** Persistent empty envelope; neither legacy identities nor another owner are adopted. */
    fun clearConfirmed(view: PersonalProfileView, confirmed: Boolean): PersonalProfileView =
        replace(view, null, confirmed)

    private fun replace(
        view: PersonalProfileView, history: PersonalProfileHistory?, confirmed: Boolean,
    ): PersonalProfileView {
        require(confirmed) { "须明确确认本人档案变更" }
        return owners.withCurrentOwner { owner ->
            synchronized(storage.lock) {
                available()
                val current = requireCurrentLocked(view, owner)
                check(current.generation < MAX_GENERATION) { "档案代次已达安全上限，原资料已保留" }
                history?.let(PersonalProfileValidation::requireHistory)
                val next = PersonalProfileEnvelope(1, owner, current.generation + 1, history)
                // Freeze caller-owned lists before any write; encoding/validation errors do no I/O.
                val bytes = json.encodeToString(next).encodeToByteArray()
                require(bytes.size <= MAX_STATE_BYTES) { "本人档案历史超过 4 MiB，本机原资料已保留" }
                val frozen = decode(bytes, owner)
                try {
                    storage.write(bytes)
                    val saved = readEnvelope(owner)
                    if (saved != frozen) throw PersonalProfileStorageUnavailableException()
                    requireNotNull(saved).view()
                } catch (failure: Exception) {
                    unavailable = true
                    if (failure is CancellationException) throw failure
                    throw PersonalProfileStorageUnavailableException()
                }
            }
        }
    }

    private fun requireCurrentLocked(view: PersonalProfileView, owner: String): PersonalProfileView {
        requireOwner(owner)
        if (view.ownerScope != owner) throw PersonalProfileOwnerMismatchException()
        val current = readView(owner)
        // Compare complete displayed content as well as generation; never refresh CAS at commit.
        if (current != view) throw PersonalProfileGenerationMismatchException()
        return current
    }

    private fun readView(owner: String): PersonalProfileView =
        readEnvelope(owner)?.view() ?: PersonalProfileView(owner, 0, null)

    private fun readEnvelope(owner: String): PersonalProfileEnvelope? = storage.read()?.let { decode(it, owner) }

    private fun decode(bytes: ByteArray, owner: String): PersonalProfileEnvelope {
        if (bytes.size > MAX_STATE_BYTES) throw PersonalProfileStateException()
        val envelope = try {
            json.decodeFromString<PersonalProfileEnvelope>(bytes.decodeToString(throwOnInvalidSequence = true))
        } catch (_: Exception) { throw PersonalProfileStateException() }
        if (envelope.ownerScope != owner) throw PersonalProfileOwnerMismatchException()
        try {
            requireOwner(envelope.ownerScope)
            require(envelope.version == 1 && envelope.generation in 1..MAX_GENERATION)
            envelope.history?.let(PersonalProfileValidation::requireHistory)
        } catch (_: RuntimeException) { throw PersonalProfileStateException() }
        return envelope
    }

    private fun requireOwner(owner: String) {
        require(owner.isNotBlank() && owner.codePointCount(0, owner.length) <= 4096 &&
            owner.none { it.isISOControl() } && PersonalProfileValidation.hasValidUnicode(owner)) {
            "档案资料归属格式无效"
        }
    }

    private fun PersonalProfileEnvelope.view() = PersonalProfileView(ownerScope, generation, history)
    private fun available() { if (unavailable) throw PersonalProfileStorageUnavailableException() }

    companion object {
        internal const val MAX_GENERATION = 9_007_199_254_740_991L
        internal const val MAX_STATE_BYTES = 4 * 1024 * 1024
    }
}

/** App filesDir only. Plaintext app-private data, not a claim of at-rest encryption. */
internal class AtomicPersonalProfileStorage(filesDir: File) : PersonalProfileStorage {
    private val file = AtomicFile(File(filesDir, "personal-profile-state.json"))
    override val lock: Any = synchronized(locks) { locks.getOrPut(file.baseFile.canonicalPath) { Any() } }

    override fun read(): ByteArray? = synchronized(lock) {
        try {
            file.openRead().use { input ->
                val output = ByteArrayOutputStream()
                val buffer = ByteArray(8192)
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    if (count > PersonalProfileStore.MAX_STATE_BYTES - output.size()) throw PersonalProfileStateException()
                    output.write(buffer, 0, count)
                }
                output.toByteArray()
            }
        } catch (missing: FileNotFoundException) {
            if (file.baseFile.exists() || File(file.baseFile.path + ".bak").exists()) throw missing
            null
        }
    }

    override fun write(bytes: ByteArray) = synchronized(lock) {
        require(bytes.size <= PersonalProfileStore.MAX_STATE_BYTES)
        val stream = file.startWrite()
        var finished = false
        try {
            stream.write(bytes)
            stream.fd.sync()
            file.finishWrite(stream)
            finished = true
            if (read()?.contentEquals(bytes) != true) throw PersonalProfileStorageUnavailableException()
        } catch (failure: Exception) {
            if (!finished) file.failWrite(stream)
            throw failure
        }
    }

    companion object { private val locks = mutableMapOf<String, Any>() }
}
