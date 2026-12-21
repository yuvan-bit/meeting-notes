package com.meetingnotes.app.course

import android.util.AtomicFile
import com.meetingnotes.app.data.RecordingTimeline
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

@Serializable
internal data class RecordingCourseAssociation(
    val recordingId: String, val courses: List<RecordingCourseRef>, val locked: Boolean,
    val origin: String, val semesterGeneration: Long, val timelineSha256: String? = null,
)

internal data class RecordingCourseAssociationView(
    val ownerScope: String, val generation: Long, val items: List<RecordingCourseAssociation>,
)

@Serializable
private data class RecordingCourseAssociationEnvelope(
    val version: Int, val ownerScope: String, val generation: Long, val items: List<RecordingCourseAssociation>,
)

internal class RecordingCourseAssociationChangedException : IllegalStateException("录音归类或连接已变化，请重新进入核对")
internal class RecordingCourseAssociationUnavailableException : IOException("无法确认归类保存结果，请重启应用后核对")
internal class RecordingCourseAssociationStateException : IllegalStateException("本机录音归类状态无效，原资料已保留")

internal interface RecordingCourseAssociationStorage {
    val lock: Any get() = this
    fun read(): ByteArray?
    fun write(bytes: ByteArray)
}

/**
 * One instance per process. Lock order: owner/session, semester authority, association file.
 * A manual empty selection is a durable locked-unclassified decision. It survives new timetable
 * versions, just as a selected historical reference does. No implicit read/migration or network.
 */
internal class RecordingCourseAssociationStore(
    private val storage: RecordingCourseAssociationStorage,
    private val owners: SemesterOwnerAccess,
    private val semesters: SemesterLocalStore,
) {
    private val json = Json { encodeDefaults = true; explicitNulls = true }
    private var unavailable = false

    fun load(): RecordingCourseAssociationView = owners.withCurrentOwner { owner ->
        synchronized(storage.lock) { available(); readView(owner) }
    }

    fun confirmManual(
        view: RecordingCourseAssociationView, recordingId: String, semesterView: SemesterLocalView,
        selectedLessonIds: Set<String>, confirmed: Boolean,
    ): RecordingCourseAssociationView {
        require(confirmed) { "请先核对并确认课程归类" }
        requireId(recordingId)
        require(selectedLessonIds.size <= MAX_COURSES) { "单份录音最多关联 100 次课" }
        return owners.withCurrentOwner { owner ->
            if (semesterView.ownerScope != owner) throw RecordingCourseAssociationChangedException()
            val semester = semesters.requireCurrent(semesterView)
            val snapshot = semester.snapshot
            val refs = if (selectedLessonIds.isEmpty()) emptyList() else {
                requireNotNull(snapshot) { "请先确认并保存课表" }
                require(SemesterSyncProjection.project(snapshot) is SemesterSyncProjectionResult.Success) { "课表内容无效" }
                require(selectedLessonIds.all { selected -> snapshot.rowIds.any { it.lessonId == selected } }) {
                    "选中的课次已变化，请重新核对"
                }
                snapshot.rowIds.mapIndexedNotNull { index, ids ->
                    if (ids.lessonId in selectedLessonIds) RecordingCourseAssociationEngine.ref(snapshot, index) else null
                }
            }
            synchronized(storage.lock) {
                val current = requireCurrent(view, owner)
                persist(current, RecordingCourseAssociation(recordingId, refs, true, "manual", semester.generation))
            }
        }
    }

    /** Removes the manual association only after a separate explicit confirmation. */
    fun unlockConfirmed(
        view: RecordingCourseAssociationView, recordingId: String, confirmed: Boolean,
    ): RecordingCourseAssociationView {
        require(confirmed) { "请明确确认解除人工归类锁" }
        requireId(recordingId)
        return owners.withCurrentOwner { owner ->
            synchronized(storage.lock) {
                val current = requireCurrent(view, owner)
                val item = current.items.firstOrNull { it.recordingId == recordingId }
                    ?: return@synchronized current
                persist(current, item.copy(courses = emptyList(), locked = false, origin = "unlocked", timelineSha256 = null))
            }
        }
    }

    /** No current caller supplies UTC evidence. Relative server time must never be passed as verified. */
    fun applyAutomatic(
        view: RecordingCourseAssociationView, recordingId: String, timeline: RecordingTimeline,
        semesterView: SemesterLocalView, evidence: RecordingCourseUtcEvidence,
    ): RecordingCourseAssociationView {
        requireId(recordingId)
        return owners.withCurrentOwner { owner ->
            if (semesterView.ownerScope != owner) throw RecordingCourseAssociationChangedException()
            val semester = semesters.requireCurrent(semesterView)
            synchronized(storage.lock) {
                val current = requireCurrent(view, owner)
                if (current.items.any { it.recordingId == recordingId && it.locked }) return@synchronized current
                val match = RecordingCourseAssociationEngine.match(timeline, semester.snapshot, evidence)
                val selected = match.automatic ?: return@synchronized current
                persist(current, RecordingCourseAssociation(recordingId, listOf(selected), false, "automatic",
                    semester.generation, RecordingCourseAssociationEngine.timelineSha256(timeline)))
            }
        }
    }

    private fun requireCurrent(view: RecordingCourseAssociationView, owner: String): RecordingCourseAssociationView {
        available()
        if (view.ownerScope != owner || readView(owner) != view) throw RecordingCourseAssociationChangedException()
        return view
    }

    private fun persist(
        view: RecordingCourseAssociationView, item: RecordingCourseAssociation,
    ): RecordingCourseAssociationView {
        // A repeated confirmation or retry after a durable write must be a no-op.
        // This keeps the local generation stable and avoids rewriting the file
        // when the user's decision has not changed.
        if (view.items.firstOrNull { it.recordingId == item.recordingId } == item) return view
        check(view.generation < MAX_GENERATION) { "录音归类代次已达安全上限" }
        val items = (view.items.filterNot { it.recordingId == item.recordingId } + item).sortedBy { it.recordingId }
        val next = RecordingCourseAssociationEnvelope(1, view.ownerScope, view.generation + 1L, items)
        val bytes = json.encodeToString(next).encodeToByteArray()
        require(bytes.size <= MAX_BYTES) { "本机录音归类超过 4 MiB，原资料已保留" }
        val frozen = decode(bytes, view.ownerScope).view()
        try {
            storage.write(bytes)
            if (readView(view.ownerScope) != frozen) throw RecordingCourseAssociationUnavailableException()
            return frozen
        } catch (_: Exception) {
            unavailable = true
            throw RecordingCourseAssociationUnavailableException()
        }
    }

    private fun readView(owner: String): RecordingCourseAssociationView {
        requireOwner(owner)
        return storage.read()?.let { decode(it, owner).view() } ?: RecordingCourseAssociationView(owner, 0L, emptyList())
    }

    private fun decode(bytes: ByteArray, owner: String): RecordingCourseAssociationEnvelope {
        if (bytes.size > MAX_BYTES) throw RecordingCourseAssociationStateException()
        val envelope = try { json.decodeFromString<RecordingCourseAssociationEnvelope>(bytes.decodeToString(throwOnInvalidSequence = true)) }
        catch (_: Exception) { throw RecordingCourseAssociationStateException() }
        if (envelope.ownerScope != owner) throw RecordingCourseAssociationChangedException()
        try {
            requireOwner(owner)
            require(envelope.version == 1 && envelope.generation in 1..MAX_GENERATION && envelope.items.size <= 10000)
            require(envelope.items.map { it.recordingId }.toSet().size == envelope.items.size)
            envelope.items.forEach { item ->
                requireId(item.recordingId)
                require(item.semesterGeneration in 0..MAX_GENERATION && item.courses.size <= MAX_COURSES)
                require(item.origin in setOf("manual", "automatic", "unlocked"))
                require(item.locked == (item.origin == "manual"))
                require(item.origin != "unlocked" || item.courses.isEmpty() && item.timelineSha256 == null)
                require(item.origin != "automatic" || item.courses.size == 1 && item.timelineSha256?.matches(SHA256) == true)
                require(item.timelineSha256 == null || item.timelineSha256.matches(SHA256))
                require(item.courses.map { listOf(it.semesterId, it.courseId, it.lessonId) }.toSet().size == item.courses.size)
                item.courses.forEach { ref ->
                    listOf(ref.semesterId, ref.courseId, ref.lessonId).forEach(::requireId)
                    require(ref.title.isNotBlank() && ref.title.length <= 1024 && ref.title.none { it.isISOControl() })
                    require(ref.timezone in java.time.ZoneId.getAvailableZoneIds())
                    require(ref.date.length == 10 && java.time.LocalDate.parse(ref.date).year in 1..9999)
                    require(ref.start.isEmpty() && ref.end.isEmpty() || CLOCK.matches(ref.start) && CLOCK.matches(ref.end) && ref.start < ref.end)
                    val validSections = ref.periodStart != null && ref.periodEnd != null &&
                        ref.periodStart in 1..30 && ref.periodEnd in ref.periodStart..30
                    require(ref.periodStart == null && ref.periodEnd == null || validSections)
                    require(ref.start.isNotEmpty() || validSections)
                }
            }
        } catch (_: RuntimeException) { throw RecordingCourseAssociationStateException() }
        return envelope
    }

    private fun RecordingCourseAssociationEnvelope.view() = RecordingCourseAssociationView(ownerScope, generation, items)
    private fun available() { if (unavailable) throw RecordingCourseAssociationUnavailableException() }
    private fun requireOwner(owner: String) {
        require(owner.isNotBlank() && owner.length <= 8192 && owner.none { it.isISOControl() })
    }
    private fun requireId(id: String) { require(ID.matches(id)) { "录音或课次身份格式无效" } }

    companion object {
        internal const val MAX_BYTES = 4 * 1024 * 1024
        private const val MAX_COURSES = 100
        private const val MAX_GENERATION = 9_007_199_254_740_991L
        private val ID = Regex("[A-Za-z0-9][A-Za-z0-9._:-]{0,99}")
        private val SHA256 = Regex("[a-f0-9]{64}")
        private val CLOCK = Regex("([01][0-9]|2[0-3]):[0-5][0-9]")
    }
}

internal class AtomicRecordingCourseAssociationStorage(filesDir: File) : RecordingCourseAssociationStorage {
    private val file = AtomicFile(File(filesDir, "recording-course-associations.json"))
    override val lock: Any = synchronized(locks) { locks.getOrPut(file.baseFile.canonicalPath) { Any() } }

    override fun read(): ByteArray? = synchronized(lock) {
        try {
            file.openRead().use { input ->
                val output = ByteArrayOutputStream()
                val buffer = ByteArray(8192)
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    if (count > RecordingCourseAssociationStore.MAX_BYTES - output.size()) throw RecordingCourseAssociationStateException()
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
        require(bytes.size <= RecordingCourseAssociationStore.MAX_BYTES)
        val stream = file.startWrite()
        var finished = false
        try {
            stream.write(bytes)
            stream.fd.sync()
            file.finishWrite(stream)
            finished = true
            if (read()?.contentEquals(bytes) != true) throw RecordingCourseAssociationUnavailableException()
        } catch (failure: Exception) {
            if (!finished) file.failWrite(stream)
            throw failure
        }
    }

    companion object { private val locks = mutableMapOf<String, Any>() }
}
