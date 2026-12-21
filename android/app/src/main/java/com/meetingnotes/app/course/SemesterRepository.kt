package com.meetingnotes.app.course

import android.util.AtomicFile
import kotlinx.serialization.SerializationException
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileNotFoundException
import java.nio.charset.CharacterCodingException
import java.time.ZoneId
import java.util.UUID

@Serializable
internal data class SemesterRowIds(val courseId: String, val lessonId: String)

/** IDs are paired with the normalized rows in this same atomic snapshot. */
@Serializable
internal data class SemesterSnapshot(
    val version: Int,
    val semesterId: String,
    val title: String,
    val timezone: String,
    val semester: Semester,
    val rowIds: List<SemesterRowIds>,
)

/** A committed empty state consumes legacy input just as a populated state does. */
@Serializable
internal data class SemesterRepositoryState(
    val stateVersion: Int,
    val ownerScope: String,
    val generation: Long,
    val snapshot: SemesterSnapshot?,
    val legacyConsumed: Boolean,
)

internal class SemesterOwnerMismatchException : IllegalStateException(
    "本机课表资料归属不符，原资料已保留",
)

internal class SemesterGenerationMismatchException : IllegalStateException(
    "本机课表已变化，请重新预览后确认",
)

/** Implementations must atomically replace the snapshot and never mutate the legacy input. */
internal interface SemesterSnapshotStorage {
    /** Adapters targeting the same snapshot must share a lock within the app process. */
    val lock: Any get() = this
    fun readSnapshot(): ByteArray?
    fun writeSnapshot(bytes: ByteArray)
    fun readLegacy(): ByteArray?
}

/**
 * Local identity storage only: no upload, remote deletion, or inferred course grouping.
 * Callers must hold the captured session guard when committing remote work. The lock order
 * is SettingsStore/session lock, then storage.lock; this class never acquires a session lock.
 * Generation checks protect local edits, and do not replace the captured session guard.
 */
internal class SemesterRepository(
    private val storage: SemesterSnapshotStorage,
    private val ownerScope: String,
    private val idFactory: () -> String = { UUID.randomUUID().toString() },
) {
    init { requireValidOwner(ownerScope) }

    /** Null means never created; a non-null state with snapshot=null means persistently cleared. */
    fun loadState(): SemesterRepositoryState? = synchronized(storage.lock) { readState() }

    fun load(): SemesterSnapshot? = loadState()?.snapshot

    /** Explicit first migration; any committed state, including cleared, always wins. */
    fun migrate(
        semester: Semester, title: String, timezone: String, expectedOwnerScope: String,
    ): SemesterRepositoryState = synchronized(storage.lock) {
        requireOwner(expectedOwnerScope)
        readState() ?: persist(newState(initialize(semester, title, timezone), null))
    }

    /** Read semester.json only when no envelope exists. Never mutate that original input. */
    fun migrateLegacy(
        title: String, timezone: String, expectedOwnerScope: String,
    ): SemesterRepositoryState? = synchronized(storage.lock) {
        requireOwner(expectedOwnerScope)
        readState() ?: storage.readLegacy()?.let { bytes ->
            persist(newState(initialize(readSemester(bytes), title, timezone), null))
        }
    }

    /**
     * Save a first confirmed timetable at generation 0, or confirmed changes to the loaded state.
     * Only completely equal lessons retain IDs;
     * edits need a future explicit identity-aware API to retain the edited lesson's identity.
     */
    fun saveConfirmed(
        semester: Semester, title: String, timezone: String,
        expectedOwnerScope: String, expectedGeneration: Long,
    ): SemesterRepositoryState = synchronized(storage.lock) {
        val previousState = requireCurrent(expectedOwnerScope, expectedGeneration)
        val previous = previousState?.snapshot
        if (previous == null) {
            return@synchronized persist(newState(initialize(semester, title, timezone), previousState))
        }
        val normalized = normalize(semester)
        val previousIds = previous.semester.rows.zip(previous.rowIds).toMap()
        val used = previous.allIds().toMutableSet()
        val next = SemesterSnapshot(
            version = SNAPSHOT_VERSION,
            semesterId = previous.semesterId,
            title = title,
            timezone = timezone,
            semester = normalized,
            rowIds = normalized.rows.map { row -> previousIds[row] ?: newRowIds(used) },
        )
        persist(newState(next, previousState))
    }

    /** Persisting an empty envelope prevents the retained legacy file from coming back. */
    fun clearConfirmed(expectedOwnerScope: String, expectedGeneration: Long): SemesterRepositoryState =
        synchronized(storage.lock) {
            val previous = requireCurrent(expectedOwnerScope, expectedGeneration)
            persist(newState(null, previous))
        }

    /** A validated complete remote preview is adopted without allocating or rewriting identities. */
    fun adoptConfirmed(
        snapshot: SemesterSnapshot, expectedOwnerScope: String, expectedGeneration: Long,
    ): SemesterRepositoryState = synchronized(storage.lock) {
        val previous = requireCurrent(expectedOwnerScope, expectedGeneration)
        persist(newState(snapshot, previous))
    }

    private fun requireCurrent(expectedOwnerScope: String, expectedGeneration: Long): SemesterRepositoryState? {
        requireOwner(expectedOwnerScope)
        require(expectedGeneration in 0L..MAX_GENERATION) { "课表代次无效" }
        val previous = readState()
        if (expectedGeneration != (previous?.generation ?: 0L)) throw SemesterGenerationMismatchException()
        check((previous?.generation ?: 0L) < MAX_GENERATION) { "课表代次已达安全上限，原资料已保留" }
        return previous
    }

    private fun requireOwner(expectedOwnerScope: String) {
        requireValidOwner(expectedOwnerScope)
        if (expectedOwnerScope != ownerScope) throw SemesterOwnerMismatchException()
    }

    private fun newState(snapshot: SemesterSnapshot?, previous: SemesterRepositoryState?): SemesterRepositoryState {
        val generation = previous?.generation ?: 0L
        check(generation < MAX_GENERATION) { "课表代次已达安全上限，原资料已保留" }
        return SemesterRepositoryState(STATE_VERSION, ownerScope, generation + 1L, snapshot, legacyConsumed = true)
    }

    private fun initialize(semester: Semester, title: String, timezone: String): SemesterSnapshot {
        val normalized = normalize(semester)
        val used = mutableSetOf<String>()
        val semesterId = newId(used)
        return SemesterSnapshot(
            version = SNAPSHOT_VERSION,
            semesterId = semesterId,
            title = title,
            timezone = timezone,
            semester = normalized,
            rowIds = normalized.rows.map { newRowIds(used) },
        )
    }

    private fun newRowIds(used: MutableSet<String>) = SemesterRowIds(newId(used), newId(used))

    private fun newId(used: MutableSet<String>): String = idFactory().also { id ->
        require(stableId.matches(id) && used.add(id)) { "稳定课表 ID 无效或重复" }
    }

    private fun readState(): SemesterRepositoryState? = storage.readSnapshot()?.let { bytes ->
        require(bytes.size <= MAX_SNAPSHOT_BYTES) { "稳定课表快照超过 4 MiB" }
        // Serializer errors can include source JSON. Never expose persisted owner or lesson text.
        val state = try {
            Json.decodeFromString<SemesterRepositoryState>(bytes.decodeToString(throwOnInvalidSequence = true))
        } catch (_: CharacterCodingException) {
            throw IllegalArgumentException("课表状态格式无效，原资料已保留")
        } catch (_: SerializationException) {
            throw IllegalArgumentException("课表状态格式无效，原资料已保留")
        } catch (_: IllegalArgumentException) {
            throw IllegalArgumentException("课表状态格式无效，原资料已保留")
        }
        try {
            validateState(state)
        } catch (error: SemesterOwnerMismatchException) {
            throw error
        } catch (_: RuntimeException) {
            throw IllegalArgumentException("课表状态格式无效，原资料已保留")
        }
        state
    }

    private fun persist(state: SemesterRepositoryState): SemesterRepositoryState {
        validateState(state)
        val bytes = Json.encodeToString(state).encodeToByteArray()
        require(bytes.size <= MAX_SNAPSHOT_BYTES) { "稳定课表快照超过 4 MiB" }
        storage.writeSnapshot(bytes)
        // Do not return newly allocated IDs until the committed snapshot has been read back.
        return checkNotNull(readState()).also { check(it == state) { "课表快照写入后校验失败" } }
    }

    private fun validateState(state: SemesterRepositoryState) {
        require(state.stateVersion == STATE_VERSION) { "不支持的课表状态版本" }
        requireOwner(state.ownerScope)
        require(state.generation in 1L..MAX_GENERATION && state.legacyConsumed) { "课表状态无效" }
        state.snapshot?.let(::validateSnapshot)
    }

    private fun requireValidOwner(scope: String) {
        require(scope.isNotBlank() && scope.codePointCount(0, scope.length) <= MAX_OWNER_CODE_POINTS &&
            scope.none { it.isISOControl() }) { "课表资料归属格式无效" }
    }

    private fun validateSnapshot(snapshot: SemesterSnapshot) {
        require(snapshot.version == SNAPSHOT_VERSION) { "不支持的稳定课表快照版本" }
        require(snapshot.title.isNotBlank() && snapshot.title.codePointCount(0, snapshot.title.length) <= 200 &&
            snapshot.title.none { it.isISOControl() }) { "学期标题无效" }
        require(snapshot.timezone in ZoneId.getAvailableZoneIds()) { "须明确填写学校 IANA 时区" }
        require(normalize(snapshot.semester) == snapshot.semester) { "课表快照的课程顺序无效" }
        require(snapshot.rowIds.size == snapshot.semester.rows.size) { "课次与稳定身份数量不一致" }
        val ids = snapshot.allIds()
        require(ids.all(stableId::matches) && ids.toSet().size == ids.size) { "稳定课表 ID 无效或重复" }
    }

    private fun normalize(semester: Semester): Semester =
        readSemester(Json.encodeToString(semester).encodeToByteArray())

    private fun readSemester(bytes: ByteArray): Semester = try {
        Semester.read(bytes.inputStream())
    } catch (_: RuntimeException) {
        throw IllegalArgumentException("课表内容格式无效，原资料已保留")
    }

    private fun SemesterSnapshot.allIds(): List<String> =
        listOf(semesterId) + rowIds.flatMap { listOf(it.courseId, it.lessonId) }

    companion object {
        private const val STATE_VERSION = 1
        private const val SNAPSHOT_VERSION = 1
        internal const val MAX_GENERATION: Long = 9_007_199_254_740_991L
        internal const val MAX_OWNER_CODE_POINTS = 4096
        internal const val MAX_SNAPSHOT_BYTES = 4 * 1024 * 1024
        private val stableId = Regex("[A-Za-z0-9][A-Za-z0-9._:-]{0,99}")
    }
}

/** Production adapter; tests can exercise repository recovery without Android framework methods. */
internal class AtomicSemesterSnapshotStorage(filesDir: File) : SemesterSnapshotStorage {
    private val snapshotFile = AtomicFile(File(filesDir, "semester-state.json"))
    private val legacyFile = AtomicFile(File(filesDir, "semester.json"))
    override val lock: Any = synchronized(locks) {
        locks.getOrPut(snapshotFile.baseFile.canonicalPath) { Any() }
    }

    override fun readSnapshot(): ByteArray? = synchronized(lock) {
        read(snapshotFile, SemesterRepository.MAX_SNAPSHOT_BYTES)
    }

    override fun readLegacy(): ByteArray? = synchronized(lock) { read(legacyFile, 2 * 1024 * 1024) }

    override fun writeSnapshot(bytes: ByteArray) = synchronized(lock) {
        require(bytes.size <= SemesterRepository.MAX_SNAPSHOT_BYTES)
        val stream = snapshotFile.startWrite()
        try {
            stream.write(bytes)
            snapshotFile.finishWrite(stream)
        } catch (failure: Exception) {
            snapshotFile.failWrite(stream)
            throw failure
        }
    }

    private fun read(file: AtomicFile, maxBytes: Int): ByteArray? = try {
        file.openRead().use { input ->
            val output = ByteArrayOutputStream()
            val buffer = ByteArray(8192)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                require(output.size() + count <= maxBytes) { "课表文件超过大小限制" }
                output.write(buffer, 0, count)
            }
            output.toByteArray()
        }
    } catch (missing: FileNotFoundException) {
        // A failed read of an existing snapshot is not permission to recreate its identities.
        if (file.baseFile.exists() || File(file.baseFile.path + ".bak").exists()) throw missing
        null
    }

    companion object {
        private val locks = mutableMapOf<String, Any>()
    }
}
