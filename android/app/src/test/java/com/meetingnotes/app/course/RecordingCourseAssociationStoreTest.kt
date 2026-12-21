package com.meetingnotes.app.course

import com.meetingnotes.app.data.RecordingSegment
import com.meetingnotes.app.data.RecordingTimeline
import java.io.IOException
import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class RecordingCourseAssociationStoreTest {
    private class Owners(var owner: String = "9001", var paired: Boolean = true) : SemesterOwnerAccess {
        val lock = Any()
        override fun <T> withCurrentOwner(block: (String) -> T): T = synchronized(lock) {
            if (!paired) throw SemesterLocalSessionChangedException()
            block(owner)
        }
    }
    private class SemesterStorage : SemesterSnapshotStorage {
        var bytes: ByteArray? = null
        override fun readSnapshot(): ByteArray? = bytes?.copyOf()
        override fun writeSnapshot(bytes: ByteArray) { this.bytes = bytes.copyOf() }
        override fun readLegacy(): ByteArray? = error("classification must not migrate legacy data")
    }
    private class Storage(private val owners: Owners) : RecordingCourseAssociationStorage {
        override val lock = Any()
        var bytes: ByteArray? = null
        var reads = 0
        var writes = 0
        var failBefore = false
        var failAfter = false
        var badReadback = false
        var readFailure = false
        override fun read(): ByteArray? {
            assertTrue(Thread.holdsLock(owners.lock))
            assertTrue(Thread.holdsLock(lock))
            reads++
            if (readFailure) throw IOException("synthetic disk read failure")
            return bytes?.copyOf()
        }
        override fun write(bytes: ByteArray) {
            assertTrue(Thread.holdsLock(owners.lock))
            assertTrue(Thread.holdsLock(lock))
            if (failBefore) throw IOException("synthetic private write failure")
            this.bytes = if (badReadback) null else bytes.copyOf()
            writes++
            if (failAfter) throw IOException("synthetic post-commit failure")
        }
    }
    private class Fixture {
        val owners = Owners()
        val semesterStorage = SemesterStorage()
        var ids = 0
        val semesters = SemesterLocalStore(semesterStorage, owners) { "id-${++ids}" }
        val storage = Storage(owners)
        val store = RecordingCourseAssociationStore(storage, owners, semesters)
        val term = Semester(1, "2026-12-14", 1, listOf(
            Lesson("同名课程", "2026-12-14", "08:00", "09:00", "A1", "教师", 1),
            Lesson("同名课程", "2026-12-15", "08:00", "09:00", "A1", "教师", 1),
        ))
        fun saveSemester() = semesters.saveConfirmed(semesters.readCurrent(), term)
        fun selected(view: SemesterLocalView) = setOf(view.snapshot!!.rowIds.first().lessonId)
        fun manual(view: RecordingCourseAssociationView = store.load(), semester: SemesterLocalView = saveSemester()) =
            store.confirmManual(view, "recording-1", semester, selected(semester), true)
        fun reopen() = RecordingCourseAssociationStore(storage, owners, semesters)
    }
    private fun timeline(): RecordingTimeline {
        val start = "2026-12-14T00:15:00Z"
        val end = "2026-12-14T00:45:00Z"
        return RecordingTimeline(startedAt = start, endedAt = end, deviceStartedAtMs = Instant.parse(start).toEpochMilli(),
            deviceEndedAtMs = Instant.parse(end).toEpochMilli(), timezone = "Asia/Shanghai",
            segments = listOf(RecordingSegment(start, end, 0L, 1800000L)))
    }
    private fun evidence(timeline: RecordingTimeline) =
        RecordingCourseUtcEvidence(RecordingCourseAssociationEngine.timelineSha256(timeline), 0L, true)

    @Test fun constructorHasNoIoAndReadDoesNotMigrateTimetable() {
        val f = Fixture()
        assertEquals(0, f.storage.reads)
        val view = f.store.load()
        assertEquals(0L, view.generation)
        assertTrue(view.items.isEmpty())
        assertEquals(0, f.storage.writes)
        assertEquals(0L, f.semesters.readCurrent().generation)
    }

    @Test fun manualSelectionIsDurableAndDoesNotMergeSameTitle() {
        val f = Fixture()
        val semester = f.saveSemester()
        val saved = f.manual(semester = semester)
        val item = saved.items.single()
        assertTrue(item.locked)
        assertEquals("manual", item.origin)
        assertEquals(semester.snapshot!!.rowIds.first().lessonId, item.courses.single().lessonId)
        assertEquals(saved, f.reopen().load())
    }

    @Test fun repeatingTheSameManualChoiceIsIdempotent() {
        val f = Fixture()
        val semester = f.saveSemester()
        val first = f.manual(semester = semester)
        val writes = f.storage.writes
        val repeated = f.store.confirmManual(first, "recording-1", semester, f.selected(semester), true)
        assertEquals(first, repeated)
        assertEquals(writes, f.storage.writes)
    }

    @Test fun multipleClassesCanBeManuallyAssociatedWithoutAudioCopy() {
        val f = Fixture()
        val semester = f.saveSemester()
        val saved = f.store.confirmManual(f.store.load(), "recording-1", semester,
            semester.snapshot!!.rowIds.map { it.lessonId }.toSet(), true)
        assertEquals(2, saved.items.single().courses.size)
        assertEquals(1, f.storage.writes)
    }

    @Test fun emptyManualChoicePersistsLockedUnclassifiedEvenWithoutTimetable() {
        val f = Fixture()
        val saved = f.store.confirmManual(f.store.load(), "recording-1", f.semesters.readCurrent(), emptySet(), true)
        assertTrue(saved.items.single().locked)
        assertTrue(saved.items.single().courses.isEmpty())
        assertEquals(saved, f.reopen().load())
    }

    @Test fun automaticCannotOverrideLockedUnclassified() {
        val f = Fixture()
        val semester = f.saveSemester()
        val manual = f.store.confirmManual(f.store.load(), "recording-1", semester, emptySet(), true)
        val timeline = timeline()
        assertEquals(manual, f.store.applyAutomatic(manual, "recording-1", timeline, semester, evidence(timeline)))
        assertEquals(1, f.storage.writes)
    }

    @Test fun lockedHistoricalReferencesSurviveTimetableReplacement() {
        val f = Fixture()
        val semester = f.saveSemester()
        val manual = f.manual(semester = semester)
        val newSemester = f.semesters.saveConfirmed(semester, f.term.copy(rows = f.term.rows.map { it.copy(title = "修改后的课") }))
        val timeline = timeline()
        assertEquals(manual, f.store.applyAutomatic(manual, "recording-1", timeline, newSemester, evidence(timeline)))
        assertEquals("同名课程", f.store.load().items.single().courses.single().title)
    }

    @Test fun explicitUnlockRemovesManualReferencesAndAllowsFutureReliableAutomatic() {
        val f = Fixture()
        val semester = f.saveSemester()
        val manual = f.manual(semester = semester)
        val unlocked = f.store.unlockConfirmed(manual, "recording-1", true)
        assertFalse(unlocked.items.single().locked)
        assertTrue(unlocked.items.single().courses.isEmpty())
        val timeline = timeline()
        val auto = f.store.applyAutomatic(unlocked, "recording-1", timeline, semester, evidence(timeline))
        assertEquals("automatic", auto.items.single().origin)
        assertEquals(1, auto.items.single().courses.size)
    }

    @Test fun repeatingTheSameAutomaticChoiceDoesNotAdvanceGeneration() {
        val f = Fixture()
        val semester = f.saveSemester()
        val timeline = timeline()
        val first = f.store.applyAutomatic(f.store.load(), "recording-1", timeline, semester, evidence(timeline))
        val writes = f.storage.writes
        val repeated = f.store.applyAutomatic(first, "recording-1", timeline, semester, evidence(timeline))
        assertEquals(first, repeated)
        assertEquals(writes, f.storage.writes)
    }

    @Test fun automaticWithoutUtcVerificationDoesNoWrite() {
        val f = Fixture()
        val semester = f.saveSemester()
        val before = f.store.load()
        val timeline = timeline()
        assertEquals(before, f.store.applyAutomatic(before, "recording-1", timeline, semester, evidence(timeline).copy(utcVerified = false)))
        assertEquals(0, f.storage.writes)
    }

    @Test fun staleAssociationViewCannotOverwriteLaterManualChoice() {
        val f = Fixture()
        val semester = f.saveSemester()
        val before = f.store.load()
        val saved = f.manual(before, semester)
        assertThrows(RecordingCourseAssociationChangedException::class.java) {
            f.store.confirmManual(before, "recording-1", semester, emptySet(), true)
        }
        assertEquals(saved, f.store.load())
    }

    @Test fun staleTimetableViewCannotCommitSelectedIds() {
        val f = Fixture()
        val semester = f.saveSemester()
        val before = f.store.load()
        f.semesters.updateMetadataConfirmed(semester, "新学期标题", "Asia/Shanghai")
        assertThrows(SemesterGenerationMismatchException::class.java) { f.manual(before, semester) }
        assertEquals(0, f.storage.writes)
    }

    @Test fun ownerSwitchRejectsOldViewEvenWhenBothWereEmpty() {
        val f = Fixture()
        val before = f.store.load()
        f.owners.owner = "9002"
        assertThrows(RecordingCourseAssociationChangedException::class.java) {
            f.store.unlockConfirmed(before, "recording-1", true)
        }
    }

    @Test fun unpairedSessionCannotReadOrWrite() {
        val f = Fixture()
        val before = f.store.load()
        f.owners.paired = false
        assertThrows(SemesterLocalSessionChangedException::class.java) { f.store.load() }
        assertThrows(SemesterLocalSessionChangedException::class.java) { f.store.unlockConfirmed(before, "recording-1", true) }
    }

    @Test fun unconfirmedOperationsNeverWrite() {
        val f = Fixture()
        val before = f.store.load()
        val semester = f.semesters.readCurrent()
        assertThrows(IllegalArgumentException::class.java) { f.store.confirmManual(before, "recording-1", semester, emptySet(), false) }
        assertThrows(IllegalArgumentException::class.java) { f.store.unlockConfirmed(before, "recording-1", false) }
        assertEquals(0, f.storage.writes)
    }

    @Test fun unknownLessonOrInvalidRecordingIdCannotWrite() {
        val f = Fixture()
        val semester = f.saveSemester()
        val before = f.store.load()
        assertThrows(IllegalArgumentException::class.java) { f.store.confirmManual(before, "recording-1", semester, setOf("unknown"), true) }
        assertThrows(IllegalArgumentException::class.java) { f.store.confirmManual(before, "../unsafe", semester, emptySet(), true) }
        assertEquals(0, f.storage.writes)
    }

    @Test fun uncertainWriteDisablesInstanceAndPreservesCommittedDiskForRestart() {
        val f = Fixture()
        val semester = f.saveSemester()
        val before = f.store.load()
        f.storage.failAfter = true
        val failure = assertThrows(RecordingCourseAssociationUnavailableException::class.java) { f.manual(before, semester) }
        assertFalse(failure.message!!.contains("synthetic"))
        assertThrows(RecordingCourseAssociationUnavailableException::class.java) { f.store.load() }
        assertTrue(f.reopen().load().items.single().locked)
    }

    @Test fun failedWriteBeforeCommitAlsoDisablesInstance() {
        val f = Fixture()
        val semester = f.saveSemester()
        val before = f.store.load()
        f.storage.failBefore = true
        assertThrows(RecordingCourseAssociationUnavailableException::class.java) { f.manual(before, semester) }
        assertThrows(RecordingCourseAssociationUnavailableException::class.java) { f.store.load() }
        assertTrue(f.reopen().load().items.isEmpty())
    }

    @Test fun readbackMismatchDisablesInstance() {
        val f = Fixture()
        val semester = f.saveSemester()
        val before = f.store.load()
        f.storage.badReadback = true
        assertThrows(RecordingCourseAssociationUnavailableException::class.java) { f.manual(before, semester) }
        assertThrows(RecordingCourseAssociationUnavailableException::class.java) { f.store.load() }
    }

    @Test fun badJsonAndInvalidUtf8NeverBecomeEmptyStateOrExposeContents() {
        val f = Fixture()
        f.storage.bytes = "private malformed JSON".encodeToByteArray()
        val failure = assertThrows(RecordingCourseAssociationStateException::class.java) { f.store.load() }
        assertFalse(failure.message!!.contains("private"))
        f.storage.bytes = byteArrayOf(0xc3.toByte(), 0x28)
        assertThrows(RecordingCourseAssociationStateException::class.java) { f.store.load() }
        assertEquals(0, f.storage.writes)
    }

    @Test fun ordinaryReadFailureIsNotMaskedAsEmptyState() {
        val f = Fixture()
        f.storage.readFailure = true
        assertThrows(IOException::class.java) { f.store.load() }
        assertEquals(0, f.storage.writes)
    }

    @Test fun oversizedStateIsRejectedBeforeParsing() {
        val f = Fixture()
        f.storage.bytes = ByteArray(RecordingCourseAssociationStore.MAX_BYTES + 1)
        assertThrows(RecordingCourseAssociationStateException::class.java) { f.store.load() }
    }

    @Test fun fullContentCasRejectsUnexpectedSameGenerationEdit() {
        val f = Fixture()
        val semester = f.saveSemester()
        val saved = f.manual(semester = semester)
        f.storage.bytes = f.storage.bytes!!.decodeToString().replace("同名课程", "文件被外部更改").encodeToByteArray()
        assertThrows(RecordingCourseAssociationChangedException::class.java) { f.store.unlockConfirmed(saved, "recording-1", true) }
    }

    @Test fun unlockedAbsentRecordingDoesNotAllocateState() {
        val f = Fixture()
        val view = f.store.load()
        assertEquals(view, f.store.unlockConfirmed(view, "recording-1", true))
        assertEquals(0, f.storage.writes)
    }
}
