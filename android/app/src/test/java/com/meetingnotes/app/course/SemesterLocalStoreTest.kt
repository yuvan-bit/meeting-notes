package com.meetingnotes.app.course

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.IOException
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class SemesterLocalStoreTest {
    private val owner = "[\"https://synthetic.invalid\",\"9001\"]"
    private val otherOwner = "[\"https://other.invalid\",\"9002\"]"

    private class Owners(var owner: String, var paired: Boolean = true) : SemesterOwnerAccess {
        val lock = Any()
        override fun <T> withCurrentOwner(block: (String) -> T): T = synchronized(lock) {
            if (!paired || owner.isBlank()) throw SemesterLocalSessionChangedException()
            block(owner)
        }
    }

    private class Storage(private val owners: Owners, val legacy: ByteArray? = null) : SemesterSnapshotStorage {
        override val lock = Any()
        var snapshot: ByteArray? = null
        var reads = 0
        var legacyReads = 0
        var writes = 0
        var failWrite = false
        var failAfterCommit = false
        private fun assertLocks() {
            assertTrue("owner access must wrap every disk access", Thread.holdsLock(owners.lock))
            assertTrue("repository lock must wrap every disk access", Thread.holdsLock(lock))
        }
        override fun readSnapshot(): ByteArray? {
            assertLocks()
            reads++
            return snapshot?.copyOf()
        }
        override fun readLegacy(): ByteArray? {
            assertLocks()
            legacyReads++
            return legacy?.copyOf()
        }
        override fun writeSnapshot(bytes: ByteArray) {
            assertLocks()
            if (failWrite) throw IOException("synthetic write failure")
            snapshot = bytes.copyOf()
            writes++
            if (failAfterCommit) throw IOException("synthetic post-commit failure")
        }
    }

    private fun lesson(date: String = "2026-12-14") =
        Lesson("同名课程", date, "08:10", "08:55", "A101", "教师", 1)
    private fun term(vararg rows: Lesson) = Semester(1, "2026-12-14", 2, rows.toList())
    private fun newStore(storage: Storage, owners: Owners, prefix: String = "id"): SemesterLocalStore {
        var next = 0
        return SemesterLocalStore(storage, owners) { prefix + "-" + ++next }
    }

    @Test
    fun constructionAndUnconfirmedPreviewDoNotWriteOrAllocateIds() {
        val owners = Owners(owner)
        val storage = Storage(owners)
        val store = SemesterLocalStore(storage, owners) { error("no confirmed write") }
        assertEquals(0, storage.reads)
        val view = store.load()
        val preview = term(lesson())
        assertEquals(0L, view.generation)
        assertNull(view.snapshot)
        assertEquals(1, preview.rows.size)
        assertNull(store.load().snapshot)
        assertEquals(0, storage.writes)
        assertNull(storage.snapshot)
    }

    @Test
    fun missingFileFirstConfirmedSaveIsDurableAndKeepsLoadedOwner() {
        val owners = Owners(owner)
        val storage = Storage(owners)
        val store = newStore(storage, owners)
        val view = store.load()
        val saved = store.saveConfirmed(view, term(lesson()))
        assertEquals(owner, saved.ownerScope)
        assertEquals(1L, saved.generation)
        assertEquals(SemesterLocalStore.DEFAULT_TITLE, saved.snapshot!!.title)
        assertEquals(SemesterLocalStore.SCHOOL_TIMEZONE, saved.snapshot.timezone)
        assertEquals(term(lesson()), saved.snapshot.semester)
        assertEquals(saved, newStore(storage, owners).load())
        assertEquals(1, storage.writes)
    }

    @Test
    fun explicitLoadMigratesLegacyOnceAndRetainsOriginalBytes() {
        val owners = Owners(owner)
        val bytes = Json.encodeToString(term(lesson(), lesson("2026-12-15"))).encodeToByteArray()
        val storage = Storage(owners, bytes)
        val store = newStore(storage, owners)
        assertEquals(0, storage.reads)
        val view = store.load()
        assertEquals(1L, view.generation)
        assertEquals(Semester.read(bytes.inputStream()), view.snapshot!!.semester)
        assertEquals(2, view.snapshot.rowIds.map { it.courseId }.toSet().size)
        assertEquals(view, newStore(storage, owners).load())
        assertEquals(1, storage.legacyReads)
        assertEquals(1, storage.writes)
        assertArrayEquals(bytes, storage.legacy)
    }

    @Test
    fun clearReopenDoesNotReadOrReviveRetainedLegacy() {
        val owners = Owners(owner)
        val bytes = Json.encodeToString(term(lesson())).encodeToByteArray()
        val storage = Storage(owners, bytes)
        val store = newStore(storage, owners)
        val view = store.load()
        val cleared = store.clearConfirmed(view)
        assertNull(cleared.snapshot)
        assertEquals(view.generation + 1, cleared.generation)
        assertEquals(cleared, newStore(storage, owners).load())
        assertArrayEquals(bytes, storage.legacy)
        assertEquals(1, storage.legacyReads)
        assertEquals(2, storage.writes)
    }
    @Test
    fun unpairedOrMissingBoundOwnerCannotReadOrWriteAnyFile() {
        for (access in listOf(Owners(owner, paired = false), Owners(""), Owners(" "))) {
            val storage = Storage(access)
            val store = newStore(storage, access)
            val view = SemesterLocalView(owner, 0L, null)
            assertThrows(SemesterLocalSessionChangedException::class.java) { store.load() }
            assertThrows(SemesterLocalSessionChangedException::class.java) {
                store.saveConfirmed(view, term(lesson()))
            }
            assertThrows(SemesterLocalSessionChangedException::class.java) { store.clearConfirmed(view) }
            assertEquals(0, storage.reads)
            assertEquals(0, storage.legacyReads)
            assertEquals(0, storage.writes)
        }
    }

    @Test
    fun unpairBeforeLateConfirmedSaveOrClearPreservesTheLoadedState() {
        val owners = Owners(owner)
        val storage = Storage(owners)
        val store = newStore(storage, owners)
        val saved = store.saveConfirmed(store.load(), term(lesson()))
        val bytes = storage.snapshot!!.copyOf()
        val reads = storage.reads
        owners.paired = false
        assertThrows(SemesterLocalSessionChangedException::class.java) {
            store.saveConfirmed(saved, term(lesson().copy(location = "B202")))
        }
        assertThrows(SemesterLocalSessionChangedException::class.java) { store.clearConfirmed(saved) }
        assertEquals(reads, storage.reads)
        assertArrayEquals(bytes, storage.snapshot)
        assertEquals(1, storage.writes)
        owners.paired = true
        assertEquals(saved, store.load())
    }

    @Test
    fun ownerChangeBeforeLateConfirmedSaveOrClearCannotTouchTheOldState() {
        val owners = Owners(owner)
        val storage = Storage(owners)
        val store = newStore(storage, owners)
        val saved = store.saveConfirmed(store.load(), term(lesson()))
        val bytes = storage.snapshot!!.copyOf()
        val reads = storage.reads
        owners.owner = otherOwner
        assertThrows(SemesterOwnerMismatchException::class.java) {
            store.saveConfirmed(saved, term(lesson().copy(location = "B202")))
        }
        assertThrows(SemesterOwnerMismatchException::class.java) { store.clearConfirmed(saved) }
        assertEquals(reads, storage.reads)
        assertArrayEquals(bytes, storage.snapshot)
        assertEquals(1, storage.writes)
    }

    @Test
    fun twoLoadedViewsCannotOverwriteTheFirstConfirmedChange() {
        val owners = Owners(owner)
        val storage = Storage(owners)
        val store = newStore(storage, owners)
        val firstEmpty = store.load()
        val secondEmpty = store.load()
        val firstSaved = store.saveConfirmed(firstEmpty, term(lesson()))
        assertThrows(SemesterGenerationMismatchException::class.java) {
            store.saveConfirmed(secondEmpty, term(lesson().copy(location = "B202")))
        }
        val firstLoaded = store.load()
        val secondLoaded = store.load()
        val updated = store.saveConfirmed(firstLoaded, term(lesson().copy(location = "C303")))
        assertThrows(SemesterGenerationMismatchException::class.java) { store.clearConfirmed(secondLoaded) }
        assertThrows(SemesterGenerationMismatchException::class.java) {
            store.saveConfirmed(secondLoaded, term(lesson()))
        }
        assertEquals(firstSaved.generation + 1, updated.generation)
        assertEquals(updated, store.load())
        assertEquals(2, storage.writes)
    }

    @Test
    fun savedMetadataAndUnchangedRowsKeepTheirExistingIdentity() {
        val owners = Owners(owner)
        val storage = Storage(owners)
        var next = 0
        val input = term(lesson(), lesson("2026-12-15"))
        owners.withCurrentOwner { current ->
            SemesterRepository(storage, current) { "seed-" + ++next }
                .migrate(input, "已确认学校学期", "Asia/Tokyo", current)
        }
        val store = newStore(storage, owners, "new")
        val view = store.load()
        val before = view.snapshot!!
        val changed = lesson().copy(location = "B202")
        val saved = store.saveConfirmed(view, term(changed, lesson("2026-12-15")))
        val after = saved.snapshot!!
        val oldIds = before.semester.rows.zip(before.rowIds).toMap()
        val newIds = after.semester.rows.zip(after.rowIds).toMap()
        assertEquals(before.semesterId, after.semesterId)
        assertEquals(before.title, after.title)
        assertEquals(before.timezone, after.timezone)
        assertEquals(oldIds[lesson("2026-12-15")], newIds[lesson("2026-12-15")])
        assertNotEquals(oldIds[lesson()], newIds[changed])
        assertEquals(0, storage.legacyReads)
    }

    @Test
    fun periodOnlyRowsRemainWithoutClockTimesWhenSavedAndReopened() {
        val owners = Owners(owner)
        val storage = Storage(owners)
        val store = newStore(storage, owners)
        val input = term(lesson().copy(start = "", end = "", periodStart = 1, periodEnd = 1))
            .copy(version = 2, periods = listOf(SchoolPeriod("08:10", "08:55")))
        val saved = store.saveConfirmed(store.load(), input)
        val reopened = newStore(storage, owners).load()
        assertEquals(saved, reopened)
        assertEquals(input, reopened.snapshot!!.semester)
        assertEquals("", reopened.snapshot.semester.rows.single().start)
        assertEquals("", reopened.snapshot.semester.rows.single().end)
    }

    @Test
    fun clearFromGenerationZeroCreatesPersistentEmptyState() {
        val owners = Owners(owner)
        val storage = Storage(owners)
        val store = newStore(storage, owners)
        val empty = store.load()
        val cleared = store.clearConfirmed(empty)
        assertEquals(1L, cleared.generation)
        assertNull(cleared.snapshot)
        assertEquals(cleared, newStore(storage, owners).load())
        assertThrows(SemesterGenerationMismatchException::class.java) {
            store.saveConfirmed(empty, term(lesson()))
        }
        assertEquals(1, storage.writes)
    }
    @Test
    fun corruptOrForeignEnvelopeCannotFallBackToAnOtherwiseValidLegacyFile() {
        val legacy = Json.encodeToString(term(lesson())).encodeToByteArray()
        for (foreign in listOf(false, true)) {
            val owners = Owners(owner)
            val storage = Storage(owners, legacy)
            val store = newStore(storage, owners)
            if (foreign) {
                store.saveConfirmed(SemesterLocalView(owner, 0L, null), term(lesson()))
                owners.owner = otherOwner
            } else {
                storage.snapshot = "invalid state".encodeToByteArray()
            }
            val before = storage.snapshot!!.copyOf()
            val writes = storage.writes
            if (foreign) assertThrows(SemesterOwnerMismatchException::class.java) { store.load() }
            else assertThrows(IllegalArgumentException::class.java) { store.load() }
            assertArrayEquals(before, storage.snapshot)
            assertArrayEquals(legacy, storage.legacy)
            assertEquals(0, storage.legacyReads)
            assertEquals(writes, storage.writes)
        }
    }

    @Test
    fun failedMigrationPreservesLegacyAndNeverReturnsAnUncommittedView() {
        val owners = Owners(owner)
        val bytes = Json.encodeToString(term(lesson())).encodeToByteArray()
        val storage = Storage(owners, bytes).apply { failWrite = true }
        val store = newStore(storage, owners)
        assertThrows(IOException::class.java) { store.load() }
        assertNull(storage.snapshot)
        assertArrayEquals(bytes, storage.legacy)
        assertEquals(0, storage.writes)
        storage.failWrite = false
        val committed = store.load()
        assertEquals(1L, committed.generation)
        assertEquals(committed, newStore(storage, owners).load())
        assertEquals(1, storage.writes)
    }

    @Test
    fun failedConfirmedWriteKeepsThePreviousViewAndDoesNotConsumeItsGeneration() {
        val owners = Owners(owner)
        val storage = Storage(owners)
        val store = newStore(storage, owners)
        val saved = store.saveConfirmed(store.load(), term(lesson()))
        val preview = term(lesson().copy(location = "B202"))
        storage.failWrite = true
        assertThrows(IOException::class.java) { store.saveConfirmed(saved, preview) }
        assertEquals(saved, store.load())
        assertEquals("B202", preview.rows.single().location)
        storage.failWrite = false
        val committed = store.saveConfirmed(saved, preview)
        assertEquals(saved.generation + 1, committed.generation)
        assertEquals(preview, committed.snapshot!!.semester)
        assertEquals(2, storage.writes)
    }

    @Test
    fun postCommitFailureRequiresReloadAndOldViewCannotOverwriteTheCommittedState() {
        val owners = Owners(owner)
        val storage = Storage(owners)
        val store = newStore(storage, owners)
        val view = store.load()
        storage.failAfterCommit = true
        assertThrows(IOException::class.java) { store.saveConfirmed(view, term(lesson())) }
        storage.failAfterCommit = false
        assertThrows(SemesterGenerationMismatchException::class.java) {
            store.saveConfirmed(view, term(lesson().copy(location = "B202")))
        }
        val reopened = store.load()
        assertEquals(1L, reopened.generation)
        assertEquals(term(lesson()), reopened.snapshot!!.semester)
        assertEquals(1, storage.writes)
    }
    @Test
    fun requireCurrentChecksTheCompleteCommittedViewWithoutLegacyMigration() {
        val owners = Owners(owner)
        val storage = Storage(owners)
        val store = newStore(storage, owners)
        val empty = store.readCurrent()
        assertEquals(0, storage.legacyReads)
        assertEquals(empty, store.requireCurrent(empty))
        val saved = store.saveConfirmed(empty, term(lesson()))
        val forged = saved.copy(snapshot = saved.snapshot!!.copy(title = "未保存标题"))
        assertThrows(SemesterGenerationMismatchException::class.java) { store.requireCurrent(forged) }
        assertThrows(SemesterGenerationMismatchException::class.java) { store.requireCurrent(empty) }
        assertEquals(saved, store.requireCurrent(saved))
        assertEquals(0, storage.legacyReads)
    }

    @Test
    fun adoptRequiresAnUnchangedCompleteViewAndPreservesTheIncomingIds() {
        val owners = Owners(owner)
        val storage = Storage(owners)
        val store = newStore(storage, owners)
        val initial = store.saveConfirmed(store.readCurrent(), term(lesson()))
        val remote = initial.snapshot!!.copy(semesterId = "remote-semester",
            rowIds = listOf(SemesterRowIds("remote-course", "remote-lesson")))
        val forged = initial.copy(snapshot = initial.snapshot.copy(title = "未保存标题"))
        assertThrows(SemesterGenerationMismatchException::class.java) { store.adoptConfirmed(forged, remote) }
        val adopted = store.adoptConfirmed(initial, remote)
        assertEquals(remote, adopted.snapshot)
        assertEquals(initial.generation + 1, adopted.generation)
        assertThrows(SemesterGenerationMismatchException::class.java) { store.adoptConfirmed(initial, remote) }
        owners.paired = false
        assertThrows(SemesterLocalSessionChangedException::class.java) { store.adoptConfirmed(adopted, remote) }
    }

    @Test
    fun confirmedMetadataUpdateIsDurableAndDoesNotReinterpretLocalDatesOrClocks() {
        val owners = Owners(owner)
        val storage = Storage(owners)
        val store = newStore(storage, owners)
        val input = term(
            lesson(),
            lesson("2026-12-15").copy(start = "", end = "", periodStart = 1, periodEnd = 1),
        ).copy(version = 2, periods = listOf(SchoolPeriod("08:10", "08:55")))
        val saved = store.saveConfirmed(store.readCurrent(), input)
        val updated = store.updateMetadataConfirmed(saved, "  已确认学期  ", "  America/New_York  ")
        assertEquals(saved.generation + 1, updated.generation)
        assertEquals(owner, updated.ownerScope)
        assertEquals(saved.snapshot!!.copy(title = "已确认学期", timezone = "America/New_York"), updated.snapshot)
        assertEquals(input, updated.snapshot!!.semester)
        assertEquals(updated, newStore(storage, owners).readCurrent())
        assertEquals(0, storage.legacyReads)
        assertEquals(2, storage.writes)
    }

    @Test
    fun metadataUpdateKeepsIndependentSameNameRowIdsWithoutAllocatingAnyNewIdentity() {
        val owners = Owners(owner)
        val storage = Storage(owners)
        val seed = newStore(storage, owners)
        val saved = seed.saveConfirmed(seed.readCurrent(), term(lesson(),
            lesson("2026-12-15"), lesson().copy(location = "B202")))
        val ids = saved.snapshot!!.rowIds
        assertEquals(3, ids.map { it.courseId }.toSet().size)
        assertEquals(3, ids.map { it.lessonId }.toSet().size)
        val store = SemesterLocalStore(storage, owners) { error("metadata must not allocate IDs") }
        val updated = store.updateMetadataConfirmed(saved, "修改后的学期", "Asia/Tokyo")
        assertEquals(saved.snapshot.semesterId, updated.snapshot!!.semesterId)
        assertEquals(saved.snapshot.semester, updated.snapshot.semester)
        assertEquals(ids, updated.snapshot.rowIds)
        assertEquals(updated, newStore(storage, owners).load())
    }

    @Test
    fun metadataTitleUsesUnicodeCodePointsAndInvalidInputsDoNotAccessDisk() {
        val owners = Owners(owner)
        val storage = Storage(owners)
        val store = newStore(storage, owners)
        val saved = store.saveConfirmed(store.readCurrent(), term(lesson()))
        val title = "😀".repeat(200)
        assertEquals(title to "Asia/Tokyo", validateSemesterMetadata(" $title ", " Asia/Tokyo "))
        val updated = store.updateMetadataConfirmed(saved, title, "Asia/Tokyo")
        assertEquals(title, updated.snapshot!!.title)
        val bytes = storage.snapshot!!.copyOf()
        val reads = storage.reads
        val writes = storage.writes
        for (invalid in listOf("", "   ", "😀".repeat(201), "private-title-marker\n", "private-title-marker\u0000")) {
            val error = assertThrows(IllegalArgumentException::class.java) {
                store.updateMetadataConfirmed(updated, invalid, "Asia/Tokyo")
            }
            assertEquals("学期标题须为 1 至 200 个字符，且不能包含控制字符", error.message)
        }
        assertEquals(reads, storage.reads)
        assertEquals(writes, storage.writes)
        assertArrayEquals(bytes, storage.snapshot)
    }

    @Test
    fun metadataTimezoneRequiresANamedZoneAndRejectsOffsetOrUnknownValuesWithoutDiskAccess() {
        val owners = Owners(owner)
        val storage = Storage(owners)
        val store = newStore(storage, owners)
        val saved = store.saveConfirmed(store.readCurrent(), term(lesson()))
        val reads = storage.reads
        val writes = storage.writes
        for (invalid in listOf("", "   ", "+08:00", "GMT+08:00", "Z", "private-zone-marker",
            "Asia/Shanghai\n", "A".repeat(101))) {
            val error = assertThrows(IllegalArgumentException::class.java) {
                store.updateMetadataConfirmed(saved, "学期", invalid)
            }
            assertEquals("须明确填写有效的学校 IANA 时区", error.message)
        }
        assertEquals(reads, storage.reads)
        assertEquals(writes, storage.writes)
        assertEquals(saved, store.readCurrent())
        val updated = store.updateMetadataConfirmed(saved, "学期", " UTC ")
        assertEquals("UTC", updated.snapshot!!.timezone)
    }

    @Test
    fun metadataUpdateRequiresAnExistingSnapshotAndTheExactDisplayedView() {
        val owners = Owners(owner)
        val storage = Storage(owners)
        val store = newStore(storage, owners)
        val empty = store.readCurrent()
        assertThrows(IllegalArgumentException::class.java) {
            store.updateMetadataConfirmed(empty, "学期", "Asia/Tokyo")
        }
        assertEquals(0, storage.writes)
        val saved = store.saveConfirmed(empty, term(lesson()))
        val forged = saved.copy(snapshot = saved.snapshot!!.copy(title = "未保存标题"))
        assertThrows(SemesterGenerationMismatchException::class.java) {
            store.updateMetadataConfirmed(forged, "学期", "Asia/Tokyo")
        }
        val updated = store.updateMetadataConfirmed(saved, "已确认学期", "Asia/Tokyo")
        assertThrows(SemesterGenerationMismatchException::class.java) {
            store.updateMetadataConfirmed(saved, "旧窗口修改", "Asia/Shanghai")
        }
        assertEquals(updated, store.readCurrent())
        assertEquals(2, storage.writes)
        val cleared = store.clearConfirmed(updated)
        assertThrows(IllegalArgumentException::class.java) {
            store.updateMetadataConfirmed(cleared, "学期", "Asia/Tokyo")
        }
        assertEquals(cleared, store.readCurrent())
        assertEquals(3, storage.writes)
    }

    @Test
    fun changedOwnerOrUnpairedSessionCannotSubmitALateMetadataUpdate() {
        for (unpaired in listOf(false, true)) {
            val owners = Owners(owner)
            val storage = Storage(owners)
            val store = newStore(storage, owners)
            val saved = store.saveConfirmed(store.readCurrent(), term(lesson()))
            val bytes = storage.snapshot!!.copyOf()
            val reads = storage.reads
            if (unpaired) owners.paired = false else owners.owner = otherOwner
            if (unpaired) assertThrows(SemesterLocalSessionChangedException::class.java) {
                store.updateMetadataConfirmed(saved, "学期", "Asia/Tokyo")
            } else assertThrows(SemesterOwnerMismatchException::class.java) {
                store.updateMetadataConfirmed(saved, "学期", "Asia/Tokyo")
            }
            assertEquals(reads, storage.reads)
            assertEquals(1, storage.writes)
            assertArrayEquals(bytes, storage.snapshot)
        }
    }
}
