package com.meetingnotes.app.course

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class SemesterRepositoryTest {
    private val owner = "[\"https://synthetic.invalid\",\"9001\"]"
    private val otherOwner = "[\"https://other.invalid\",\"9002\"]"

    private class MemoryStorage(val legacy: ByteArray? = null) : SemesterSnapshotStorage {
        var snapshot: ByteArray? = null
        var legacyReads = 0
        var writes = 0
        var failBeforeCommit = false
        var failAfterCommit = false
        var failReadBack = false
        private var pendingReadFailure = false

        override fun readSnapshot(): ByteArray? {
            if (pendingReadFailure) {
                pendingReadFailure = false
                throw IOException("synthetic read-back failure")
            }
            return snapshot?.copyOf()
        }
        override fun readLegacy(): ByteArray? {
            legacyReads++
            return legacy?.copyOf()
        }
        override fun writeSnapshot(bytes: ByteArray) {
            if (failBeforeCommit) throw IOException("synthetic interrupted write")
            snapshot = bytes.copyOf()
            writes++
            if (failAfterCommit) throw IOException("synthetic interruption after commit")
            if (failReadBack) pendingReadFailure = true
        }
    }

    private fun ids(prefix: String = "id"): () -> String {
        var next = 0
        return { prefix + "-" + ++next }
    }
    private fun newRepository(storage: MemoryStorage, factory: () -> String = ids()) =
        SemesterRepository(storage, owner, factory)
    private fun lesson(date: String = "2026-12-14", title: String = "同名课程") =
        Lesson(title, date, "08:10", "08:55", "A101", "教师", 1)
    private fun term(vararg rows: Lesson) = Semester(1, "2026-12-14", 2, rows.toList())
    private fun normalized(semester: Semester) = Semester.read(Json.encodeToString(semester).byteInputStream())
    private fun SemesterSnapshot.identities() = semester.rows.zip(rowIds).toMap()
    private fun SemesterSnapshot.allIds() = listOf(semesterId) + rowIds.flatMap { listOf(it.courseId, it.lessonId) }
    private fun SemesterRepository.migrateTerm(
        input: Semester = term(lesson()), title: String = "学期", timezone: String = "Asia/Shanghai",
    ) = migrate(input, title, timezone, owner)
    private fun SemesterRepository.saveTerm(
        input: Semester, generation: Long, title: String = "学期", timezone: String = "Asia/Shanghai",
    ) = saveConfirmed(input, title, timezone, owner, generation)
    private fun remoteSnapshot(): SemesterSnapshot = SemesterSnapshot(
        1, "remote-semester", "远端学期", "Asia/Tokyo", normalized(term(lesson(), lesson("2026-12-15"))),
        listOf(SemesterRowIds("remote-course-a", "remote-lesson-a"), SemesterRowIds("remote-course-b", "remote-lesson-b")),
    )

    @Test
    fun loadDoesNotReadLegacyOrAllocateTemporaryIds() {
        val storage = MemoryStorage(Json.encodeToString(term(lesson())).encodeToByteArray())
        val repository = newRepository(storage) { error("load must not allocate IDs") }
        assertNull(repository.loadState())
        assertNull(repository.load())
        assertEquals(0, storage.legacyReads)
        assertEquals(0, storage.writes)
    }

    @Test
    fun unicodeSemesterTitleRetainsTheServerCodePointLimitAcrossReopen() {
        val storage = MemoryStorage()
        val repository = newRepository(storage)
        val title = "📚".repeat(200)
        val state = repository.migrateTerm(title = title)
        assertEquals(title, newRepository(storage).load()!!.title)
        assertThrows(IllegalArgumentException::class.java) {
            repository.saveTerm(state.snapshot!!.semester, state.generation, "📚".repeat(201))
        }
        assertEquals(state, repository.loadState())
        assertEquals(1, storage.writes)
    }

    @Test
    fun explicitMigrationPreservesCompleteContentAndNeverGroupsSameNamedRows() {
        val input = term(lesson("2026-12-15").copy(teacher = "教师乙"), lesson())
        val storage = MemoryStorage()
        val state = newRepository(storage).migrateTerm(input, "已确认学期")
        val snapshot = state.snapshot!!
        assertEquals(normalized(input), snapshot.semester)
        assertEquals("已确认学期", snapshot.title)
        assertEquals("Asia/Shanghai", snapshot.timezone)
        assertEquals(2, snapshot.rowIds.map { it.courseId }.toSet().size)
        assertEquals(2, snapshot.rowIds.map { it.lessonId }.toSet().size)
        assertEquals(5, snapshot.allIds().toSet().size)
        assertEquals(owner, state.ownerScope)
        assertEquals(1L, state.generation)
        assertEquals(1, state.stateVersion)
        assertTrue(state.legacyConsumed)
        assertEquals(state, newRepository(storage) { error("reopen must not allocate IDs") }.loadState())
        assertEquals(0, storage.legacyReads)
    }

    @Test
    fun legacyVersionOneMigrationIsDurableAndLeavesOriginalBytesUntouched() {
        val legacy = """{"version":1,"monday":"2026-12-14","weeks":2,"rows":[{"title":"旧课程","date":"2026-12-14","start":"08:10","end":"08:55","location":"旧教室","teacher":"旧教师","week":1}]}""".encodeToByteArray()
        val storage = MemoryStorage(legacy)
        val state = newRepository(storage).migrateLegacy("旧学期", "Asia/Shanghai", owner)!!
        val reopened = newRepository(storage) { error("committed IDs must be reused") }
        assertEquals(Semester.read(legacy.inputStream()), state.snapshot!!.semester)
        assertEquals(state, reopened.loadState())
        assertEquals(state, reopened.migrateLegacy("ignored title", "ignored timezone", owner))
        assertArrayEquals(legacy, storage.legacy)
        assertEquals(1, storage.legacyReads)
        assertEquals(1, storage.writes)
    }
    @Test
    fun legacyVersionTwoSectionsKeepUnknownClocksWithAndWithoutSchoolSchedule() {
        val sections = lesson().copy(start = "", end = "", periodStart = 1, periodEnd = 2)
        for (periods in listOf(emptyList(), listOf(
            SchoolPeriod("08:10", "08:55"), SchoolPeriod("09:05", "09:50"),
        ))) {
            val input = term(sections).copy(version = 2, periods = periods)
            val bytes = Json.encodeToString(input).encodeToByteArray()
            val storage = MemoryStorage(bytes)
            val state = newRepository(storage).migrateLegacy("节次学期", "Asia/Shanghai", owner)!!
            val reopened = newRepository(storage).load()!!
            assertEquals(input, state.snapshot!!.semester)
            assertEquals(state.snapshot, reopened)
            assertEquals("", reopened.semester.rows.single().start)
            assertEquals("", reopened.semester.rows.single().end)
            assertEquals(1, reopened.semester.rows.single().periodStart)
            assertEquals(2, reopened.semester.rows.single().periodEnd)
            assertArrayEquals(bytes, storage.legacy)
        }
    }

    @Test
    fun existingStateWinsWithoutReadingOrReplacingLegacy() {
        val storage = MemoryStorage("invalid legacy input".encodeToByteArray())
        val repository = newRepository(storage)
        val original = repository.migrateTerm()
        assertEquals(original, repository.migrateTerm(term(lesson(title = "新课程")), "新学期", "Asia/Tokyo"))
        assertEquals(original, repository.migrateLegacy("ignored", "ignored", owner))
        assertEquals(0, storage.legacyReads)
        assertEquals(1, storage.writes)
    }

    @Test
    fun interruptedMigrationBeforeCommitKeepsLegacyAndNeverExposesUncommittedIds() {
        val bytes = Json.encodeToString(term(lesson())).encodeToByteArray()
        val storage = MemoryStorage(bytes).apply { failBeforeCommit = true }
        val generated = mutableListOf<String>()
        val factory = ids()
        val repository = newRepository(storage) { factory().also { generated.add(it) } }
        assertThrows(IOException::class.java) { repository.migrateLegacy("学期", "Asia/Shanghai", owner) }
        val uncommittedIds = generated.toSet()
        assertNull(newRepository(storage).loadState())
        assertArrayEquals(bytes, storage.legacy)
        assertEquals(0, storage.writes)
        storage.failBeforeCommit = false
        val committed = repository.migrateLegacy("学期", "Asia/Shanghai", owner)!!
        assertTrue(committed.snapshot!!.allIds().none { it in uncommittedIds })
        assertEquals(committed, newRepository(storage).loadState())
    }

    @Test
    fun interruptionAfterCommitReopensTheCommittedIdsWithoutMigratingAgain() {
        val storage = MemoryStorage(Json.encodeToString(term(lesson())).encodeToByteArray())
            .apply { failAfterCommit = true }
        val repository = newRepository(storage)
        assertThrows(IOException::class.java) { repository.migrateLegacy("学期", "Asia/Shanghai", owner) }
        val committed = Json.decodeFromString<SemesterRepositoryState>(storage.snapshot!!.decodeToString())
        storage.failAfterCommit = false
        val reopened = newRepository(storage) { error("already committed") }
        assertEquals(committed, reopened.loadState())
        assertEquals(committed, reopened.migrateLegacy("ignored", "ignored", owner))
        assertEquals(1, storage.legacyReads)
        assertEquals(1, storage.writes)
    }

    @Test
    fun readBackFailureDoesNotReturnIdsAndReopenUsesTheCommittedEnvelope() {
        val storage = MemoryStorage().apply { failReadBack = true }
        val repository = newRepository(storage)
        assertThrows(IOException::class.java) { repository.migrateTerm() }
        val committed = Json.decodeFromString<SemesterRepositoryState>(storage.snapshot!!.decodeToString())
        assertEquals(committed, newRepository(storage) { error("committed IDs must survive") }.loadState())
        assertEquals(1, storage.writes)
    }

    @Test
    fun clearPersistsAcrossReopenAndNeitherMigrationCanReviveLegacy() {
        val bytes = Json.encodeToString(term(lesson())).encodeToByteArray()
        val storage = MemoryStorage(bytes)
        val repository = newRepository(storage)
        val original = repository.migrateLegacy("学期", "Asia/Shanghai", owner)!!
        val cleared = repository.clearConfirmed(owner, original.generation)
        val reopened = newRepository(storage) { error("clear must not generate IDs") }
        assertEquals(2L, cleared.generation)
        assertNull(cleared.snapshot)
        assertTrue(cleared.legacyConsumed)
        assertEquals(cleared, reopened.loadState())
        assertNull(reopened.load())
        assertEquals(cleared, reopened.migrateLegacy("ignored", "ignored", owner))
        assertEquals(cleared, reopened.migrateTerm())
        assertEquals(1, storage.legacyReads)
        assertArrayEquals(bytes, storage.legacy)
        assertEquals(2, storage.writes)
    }

    @Test
    fun clearBeforeMigrationConsumesLegacyWithoutReadingOrAllocatingIds() {
        val storage = MemoryStorage("invalid legacy input".encodeToByteArray())
        val repository = newRepository(storage) { error("clear must not allocate IDs") }
        val cleared = repository.clearConfirmed(owner, 0L)
        assertEquals(1L, cleared.generation)
        assertNull(cleared.snapshot)
        assertEquals(cleared, newRepository(storage).loadState())
        assertEquals(cleared, repository.migrateLegacy("ignored", "ignored", owner))
        assertEquals(0, storage.legacyReads)
    }

    @Test
    fun confirmedSaveAfterClearStartsNewLocalIdentities() {
        val storage = MemoryStorage()
        val repository = newRepository(storage)
        val original = repository.migrateTerm()
        val cleared = repository.clearConfirmed(owner, original.generation)
        val originalSnapshot = original.snapshot!!
        val saved = repository.saveTerm(originalSnapshot.semester, cleared.generation)
        val savedSnapshot = saved.snapshot!!
        assertEquals(3L, saved.generation)
        assertEquals(originalSnapshot.semester, savedSnapshot.semester)
        assertTrue(savedSnapshot.allIds().none { it in originalSnapshot.allIds() })
        assertEquals(saved, newRepository(storage).loadState())
    }
    @Test
    fun confirmedSaveMatchesCompleteLessonsInsteadOfNamesOrPositions() {
        val first = lesson()
        val unchanged = lesson("2026-12-15")
        val storage = MemoryStorage()
        val repository = newRepository(storage)
        val previous = repository.migrateTerm(term(first, unchanged))
        val changed = first.copy(location = "B202")
        val added = first.copy(start = "07:00", end = "07:45")
        val next = repository.saveTerm(term(unchanged, changed, added), previous.generation)
        val before = previous.snapshot!!
        val after = next.snapshot!!
        assertEquals(before.semesterId, after.semesterId)
        assertEquals(before.identities()[unchanged], after.identities()[unchanged])
        assertNotEquals(before.identities()[first], after.identities()[changed])
        assertNotEquals(after.identities()[changed], after.identities()[added])
        assertFalse(before.rowIds.any { it == after.identities()[added] })
        assertEquals(next, newRepository(storage).loadState())
    }

    @Test
    fun everyChangedLessonFieldGetsIndependentNewIds() {
        val original = lesson().copy(periodStart = 1, periodEnd = 3)
        val edits = listOf(
            original.copy(title = "另一个标题"), original.copy(date = "2026-12-15"),
            original.copy(start = "08:11"), original.copy(end = "09:00"),
            original.copy(location = "B202"), original.copy(teacher = "另一位教师"),
            original.copy(date = "2026-12-21", week = 2), original.copy(periodStart = 2),
            original.copy(periodEnd = 2), original.copy(periodStart = null, periodEnd = null),
        )
        for (edited in edits) {
            val repository = newRepository(MemoryStorage())
            val initial = term(original).copy(version = 2)
            val previous = repository.migrateTerm(initial)
            val next = repository.saveTerm(initial.copy(rows = listOf(edited)), previous.generation)
            val previousIds = previous.snapshot!!.rowIds.single()
            val nextIds = next.snapshot!!.rowIds.single()
            assertNotEquals(previousIds.courseId, nextIds.courseId)
            assertNotEquals(previousIds.lessonId, nextIds.lessonId)
        }
    }

    @Test
    fun unchangedConfirmedSavePreservesIdsButAdvancesGeneration() {
        val input = term(lesson(), lesson("2026-12-15"))
        val storage = MemoryStorage()
        val repository = newRepository(storage)
        val previous = repository.migrateTerm(input)
        val next = repository.saveTerm(input.copy(rows = input.rows.reversed()), previous.generation)
        assertEquals(previous.snapshot, next.snapshot)
        assertEquals(previous.generation + 1, next.generation)
        assertEquals(2, storage.writes)
        assertThrows(SemesterGenerationMismatchException::class.java) {
            repository.clearConfirmed(owner, previous.generation)
        }
    }

    @Test
    fun scheduleAndMetadataChangesPreserveRowIdsWithoutMaterializingClocks() {
        val sections = lesson().copy(start = "", end = "", periodStart = 1, periodEnd = 1)
        val input = term(sections).copy(version = 2)
        val storage = MemoryStorage()
        val repository = newRepository(storage)
        val previous = repository.migrateTerm(input)
        val changed = input.copy(periods = listOf(SchoolPeriod("08:10", "08:55")))
        val next = repository.saveTerm(changed, previous.generation, "已改标题", "Asia/Tokyo")
        val before = previous.snapshot!!
        val after = next.snapshot!!
        assertEquals(before.semesterId, after.semesterId)
        assertEquals(before.rowIds, after.rowIds)
        assertEquals(changed, after.semester)
        assertEquals("", after.semester.rows.single().start)
        assertEquals("", after.semester.rows.single().end)
        assertEquals("Asia/Tokyo", newRepository(storage).load()!!.timezone)
    }

    @Test
    fun failedMutationsBeforeCommitKeepTheWholePreviousEnvelopeAndLegacy() {
        val bytes = Json.encodeToString(term(lesson())).encodeToByteArray()
        for (mutation in 0..2) {
            val storage = MemoryStorage(bytes)
            val repository = newRepository(storage)
            val previous = repository.migrateLegacy("学期", "Asia/Shanghai", owner)!!
            val committedBytes = storage.snapshot!!.copyOf()
            storage.failBeforeCommit = true
            assertThrows(IOException::class.java) {
                when (mutation) {
                    0 -> repository.saveTerm(term(lesson().copy(location = "B202")), previous.generation)
                    1 -> repository.clearConfirmed(owner, previous.generation)
                    else -> repository.adoptConfirmed(remoteSnapshot(), owner, previous.generation)
                }
            }
            assertEquals(previous, newRepository(storage).loadState())
            assertArrayEquals(committedBytes, storage.snapshot)
            assertArrayEquals(bytes, storage.legacy)
            assertEquals(1, storage.writes)
        }
    }

    @Test
    fun interruptionAfterSaveClearOrAdoptCommitRecoversTheNewGeneration() {
        for (mutation in 0..2) {
            val storage = MemoryStorage()
            val repository = newRepository(storage)
            val previous = repository.migrateTerm()
            storage.failAfterCommit = true
            assertThrows(IOException::class.java) {
                when (mutation) {
                    0 -> repository.saveTerm(term(lesson().copy(location = "B202")), previous.generation)
                    1 -> repository.clearConfirmed(owner, previous.generation)
                    else -> repository.adoptConfirmed(remoteSnapshot(), owner, previous.generation)
                }
            }
            storage.failAfterCommit = false
            val committed = newRepository(storage).loadState()!!
            assertEquals(previous.generation + 1, committed.generation)
            when (mutation) {
                0 -> assertEquals("B202", committed.snapshot!!.semester.rows.single().location)
                1 -> assertNull(committed.snapshot)
                else -> assertEquals(remoteSnapshot(), committed.snapshot)
            }
            assertThrows(SemesterGenerationMismatchException::class.java) {
                repository.adoptConfirmed(remoteSnapshot(), owner, previous.generation)
            }
            assertEquals(committed, repository.loadState())
            assertEquals(2, storage.writes)
        }
    }

    @Test
    fun invalidMetadataAndIdCollisionsCannotCommitAMigration() {
        for (timezone in listOf("", "+08:00", "Unknown/School")) {
            val storage = MemoryStorage()
            assertThrows(IllegalArgumentException::class.java) {
                newRepository(storage).migrateTerm(timezone = timezone)
            }
            assertNull(storage.snapshot)
        }
        for (title in listOf("", " ", "x".repeat(201), "学期\n标题")) {
            val storage = MemoryStorage()
            assertThrows(IllegalArgumentException::class.java) { newRepository(storage).migrateTerm(title = title) }
            assertNull(storage.snapshot)
        }
        for (badId in listOf("duplicate", "invalid id")) {
            val storage = MemoryStorage()
            assertThrows(IllegalArgumentException::class.java) { newRepository(storage) { badId }.migrateTerm() }
            assertNull(storage.snapshot)
        }
    }

    @Test
    fun confirmedFirstSaveUsesGenerationZeroAndNeverReadsLegacy() {
        val storage = MemoryStorage()
        val repository = newRepository(storage)
        assertNull(repository.loadState())
        val saved = repository.saveTerm(term(lesson()), 0L)
        assertEquals(1L, saved.generation)
        assertEquals(normalized(term(lesson())), saved.snapshot!!.semester)
        assertEquals(saved, repository.loadState())
        assertThrows(SemesterGenerationMismatchException::class.java) {
            repository.saveTerm(term(lesson()), 0L)
        }
        assertEquals(0, storage.legacyReads)
    }
    @Test
    fun invalidOwnersAreRejectedWithoutIncludingTheirValuesInDiagnostics() {
        val invalidOwners = listOf("", " ", "sensitive-owner\ncontrol", "sensitive-owner\u0000control",
            "sensitive-owner\u007fcontrol", "x".repeat(SemesterRepository.MAX_OWNER_CODE_POINTS + 1))
        for (invalid in invalidOwners) {
            val error = assertThrows(IllegalArgumentException::class.java) {
                SemesterRepository(MemoryStorage(), invalid)
            }
            if (invalid.isNotBlank()) assertFalse(error.toString().contains(invalid))
            assertNull(error.cause)
        }
        val maximum = "x".repeat(SemesterRepository.MAX_OWNER_CODE_POINTS)
        assertNull(SemesterRepository(MemoryStorage(), maximum).loadState())
    }

    @Test
    fun wrongExpectedOwnerRejectsEveryMutationAndMigration() {
        val storage = MemoryStorage(Json.encodeToString(term(lesson())).encodeToByteArray())
        val repository = newRepository(storage)
        val state = repository.migrateTerm()
        val actions: List<() -> Any?> = listOf(
            { repository.saveConfirmed(term(lesson()), "学期", "Asia/Shanghai", otherOwner, state.generation) },
            { repository.clearConfirmed(otherOwner, state.generation) },
            { repository.adoptConfirmed(remoteSnapshot(), otherOwner, state.generation) },
            { repository.migrate(term(lesson()), "学期", "Asia/Shanghai", otherOwner) },
            { repository.migrateLegacy("学期", "Asia/Shanghai", otherOwner) },
        )
        for (action in actions) {
            val error = assertThrows(SemesterOwnerMismatchException::class.java) { action() }
            assertFalse(error.toString().contains(owner))
            assertFalse(error.toString().contains(otherOwner))
            assertEquals(state, repository.loadState())
        }
        assertEquals(1, storage.writes)
        assertEquals(0, storage.legacyReads)
    }

    @Test
    fun foreignEnvelopeCannotBeReadMigratedClearedOrAdopted() {
        val storage = MemoryStorage(Json.encodeToString(term(lesson())).encodeToByteArray())
        val state = newRepository(storage).migrateTerm()
        val foreign = SemesterRepository(storage, otherOwner) { error("foreign input must not allocate IDs") }
        val actions: List<() -> Any?> = listOf(
            { foreign.loadState() }, { foreign.load() },
            { foreign.migrateLegacy("学期", "Asia/Shanghai", otherOwner) },
            { foreign.migrate(term(lesson()), "学期", "Asia/Shanghai", otherOwner) },
            { foreign.clearConfirmed(otherOwner, state.generation) },
            { foreign.adoptConfirmed(remoteSnapshot(), otherOwner, state.generation) },
        )
        for (action in actions) {
            val error = assertThrows(SemesterOwnerMismatchException::class.java) { action() }
            assertFalse(error.toString().contains(owner))
            assertFalse(error.toString().contains(otherOwner))
        }
        assertEquals(state, newRepository(storage).loadState())
        assertEquals(0, storage.legacyReads)
        assertEquals(1, storage.writes)
    }

    @Test
    fun staleGenerationCannotSaveClearOrAdoptAfterALocalEdit() {
        val storage = MemoryStorage()
        val repository = newRepository(storage)
        val original = repository.migrateTerm()
        val changed = repository.saveTerm(term(lesson().copy(location = "B202")), original.generation)
        assertThrows(SemesterGenerationMismatchException::class.java) {
            repository.saveTerm(term(lesson()), original.generation)
        }
        assertThrows(SemesterGenerationMismatchException::class.java) {
            repository.clearConfirmed(owner, original.generation)
        }
        assertThrows(SemesterGenerationMismatchException::class.java) {
            repository.adoptConfirmed(remoteSnapshot(), owner, original.generation)
        }
        assertEquals(changed, repository.loadState())
        assertEquals(2, storage.writes)
    }

    @Test
    fun lateRemotePreviewCannotResurrectAClearedLocalSemester() {
        val storage = MemoryStorage()
        val repository = newRepository(storage)
        val beforePreview = repository.migrateTerm()
        val cleared = repository.clearConfirmed(owner, beforePreview.generation)
        assertThrows(SemesterGenerationMismatchException::class.java) {
            repository.adoptConfirmed(remoteSnapshot(), owner, beforePreview.generation)
        }
        assertThrows(SemesterGenerationMismatchException::class.java) {
            repository.adoptConfirmed(remoteSnapshot(), owner, 0L)
        }
        assertEquals(cleared, newRepository(storage).loadState())
        assertNull(repository.load())
        assertEquals(2, storage.writes)
    }

    @Test
    fun adoptPreservesEveryRemoteIdentityAndBusinessFieldWithoutAllocatingIds() {
        val storage = MemoryStorage()
        val initial = newRepository(storage).migrateTerm()
        val repository = newRepository(storage) { error("adoption must not allocate IDs") }
        val remote = remoteSnapshot()
        val adopted = repository.adoptConfirmed(remote, owner, initial.generation)
        assertEquals(remote, adopted.snapshot)
        assertEquals(initial.generation + 1, adopted.generation)
        assertEquals(owner, adopted.ownerScope)
        assertEquals(adopted, newRepository(storage).loadState())
        assertEquals(remote.allIds(), repository.load()!!.allIds())
    }

    @Test
    fun adoptCanCreateFirstStateWithoutReadingLegacy() {
        val storage = MemoryStorage("invalid legacy input".encodeToByteArray())
        val repository = newRepository(storage) { error("first adoption must not allocate IDs") }
        val remote = remoteSnapshot()
        val adopted = repository.adoptConfirmed(remote, owner, 0L)
        assertEquals(1L, adopted.generation)
        assertEquals(remote, adopted.snapshot)
        assertTrue(adopted.legacyConsumed)
        assertEquals(adopted, repository.migrateLegacy("ignored", "ignored", owner))
        assertEquals(0, storage.legacyReads)
    }
    @Test
    fun corruptOrBareVersionOneSnapshotNeverFallsBackAndDoesNotLeakInput() {
        val legacy = Json.encodeToString(term(lesson())).encodeToByteArray()
        val source = MemoryStorage()
        val valid = newRepository(source).migrateTerm()
        val invalidBytes = listOf(
            "not a snapshot".encodeToByteArray(),
            ("{\"ownerScope\":\"" + "sensitive-owner" + "\",broken}").encodeToByteArray(),
            Json.encodeToString(valid.snapshot!!).encodeToByteArray(),
            byteArrayOf(0xc3.toByte(), 0x28),
        )
        for (bytes in invalidBytes) {
            val storage = MemoryStorage(legacy).apply { snapshot = bytes }
            val repository = newRepository(storage) { error("bad state must not allocate IDs") }
            val error = assertThrows(IllegalArgumentException::class.java) { repository.loadState() }
            assertEquals("课表状态格式无效，原资料已保留", error.message)
            assertFalse(error.toString().contains("sensitive-owner"))
            assertNull(error.cause)
            assertThrows(IllegalArgumentException::class.java) {
                repository.migrateLegacy("学期", "Asia/Shanghai", owner)
            }
            assertEquals(0, storage.legacyReads)
            assertEquals(0, storage.writes)
            assertArrayEquals(bytes, storage.snapshot)
        }
    }

    @Test
    fun invalidEnvelopeVersionsGenerationsAndIdentityMappingsAreRejected() {
        val storage = MemoryStorage()
        val repository = newRepository(storage)
        val valid = repository.migrateTerm(term(lesson(), lesson("2026-12-15")))
        val snapshot = valid.snapshot!!
        val invalidSnapshots = listOf(
            snapshot.copy(version = 2), snapshot.copy(rowIds = emptyList()),
            snapshot.copy(rowIds = listOf(snapshot.rowIds[0], snapshot.rowIds[0])),
            snapshot.copy(rowIds = listOf(snapshot.rowIds[0], snapshot.rowIds[1].copy(courseId = snapshot.rowIds[0].courseId))),
            snapshot.copy(timezone = "+08:00"),
            snapshot.copy(semester = snapshot.semester.copy(rows = snapshot.semester.rows.reversed())),
        )
        val invalidStates = invalidSnapshots.map { valid.copy(snapshot = it) } + listOf(
            valid.copy(stateVersion = 2), valid.copy(generation = 0L), valid.copy(generation = -1L),
            valid.copy(generation = SemesterRepository.MAX_GENERATION + 1L), valid.copy(legacyConsumed = false),
            valid.copy(ownerScope = ""), valid.copy(ownerScope = "owner\ncontrol"),
            valid.copy(ownerScope = "x".repeat(SemesterRepository.MAX_OWNER_CODE_POINTS + 1)),
        )
        for (state in invalidStates) {
            storage.snapshot = Json.encodeToString(state).encodeToByteArray()
            assertThrows(IllegalArgumentException::class.java) { repository.loadState() }
        }
        assertEquals(1, storage.writes)
        assertEquals(0, storage.legacyReads)
    }

    @Test
    fun invalidRemoteSnapshotCannotReplaceTheCurrentEnvelope() {
        val storage = MemoryStorage()
        val repository = newRepository(storage)
        val previous = repository.migrateTerm()
        val remote = remoteSnapshot()
        for (invalid in listOf(
            remote.copy(version = 2), remote.copy(rowIds = emptyList()),
            remote.copy(rowIds = listOf(remote.rowIds[0], remote.rowIds[0])),
            remote.copy(timezone = "Unknown/School"), remote.copy(title = "📚".repeat(201)),
            remote.copy(semester = remote.semester.copy(rows = remote.semester.rows.reversed())),
        )) {
            assertThrows(IllegalArgumentException::class.java) {
                repository.adoptConfirmed(invalid, owner, previous.generation)
            }
            assertEquals(previous, repository.loadState())
        }
        assertEquals(1, storage.writes)
    }

    @Test
    fun invalidExpectedGenerationsAndSafeUpperBoundCannotCommit() {
        val storage = MemoryStorage()
        val state = newRepository(storage).migrateTerm()
        val maximum = state.copy(generation = SemesterRepository.MAX_GENERATION)
        storage.snapshot = Json.encodeToString(maximum).encodeToByteArray()
        val repository = newRepository(storage) { error("exhausted generation must not allocate IDs") }
        assertEquals(maximum, repository.loadState())
        for (generation in listOf(-1L, SemesterRepository.MAX_GENERATION + 1L)) {
            assertThrows(IllegalArgumentException::class.java) { repository.clearConfirmed(owner, generation) }
        }
        assertThrows(IllegalStateException::class.java) {
            repository.saveTerm(term(lesson().copy(location = "B202")), maximum.generation)
        }
        assertThrows(IllegalStateException::class.java) { repository.clearConfirmed(owner, maximum.generation) }
        assertThrows(IllegalStateException::class.java) {
            repository.adoptConfirmed(remoteSnapshot(), owner, maximum.generation)
        }
        assertEquals(maximum, repository.loadState())
        assertEquals(1, storage.writes)
    }

    @Test
    fun concurrentRepositoryInstancesCommitOneSharedMigration() {
        val storage = MemoryStorage()
        val counter = AtomicInteger()
        val first = newRepository(storage) { "shared-" + counter.incrementAndGet() }
        val second = newRepository(storage) { "shared-" + counter.incrementAndGet() }
        val gate = CountDownLatch(1)
        val executor = Executors.newFixedThreadPool(2)
        try {
            val a = executor.submit<SemesterRepositoryState> { gate.await(); first.migrateTerm() }
            val b = executor.submit<SemesterRepositoryState> { gate.await(); second.migrateTerm() }
            gate.countDown()
            assertEquals(a.get(5, TimeUnit.SECONDS), b.get(5, TimeUnit.SECONDS))
            assertEquals(1, storage.writes)
            assertEquals(3, counter.get())
        } finally {
            executor.shutdownNow()
        }
    }

    @Test
    fun concurrentConfirmedMutationsWithOneGenerationHaveOnlyOneWinner() {
        val storage = MemoryStorage()
        val state = newRepository(storage).migrateTerm()
        val first = newRepository(storage) { error("clear must not allocate IDs") }
        val second = newRepository(storage) { error("adoption must not allocate IDs") }
        val gate = CountDownLatch(1)
        val executor = Executors.newFixedThreadPool(2)
        try {
            val a = executor.submit<Boolean> {
                gate.await()
                try { first.clearConfirmed(owner, state.generation); true }
                catch (_: SemesterGenerationMismatchException) { false }
            }
            val b = executor.submit<Boolean> {
                gate.await()
                try { second.adoptConfirmed(remoteSnapshot(), owner, state.generation); true }
                catch (_: SemesterGenerationMismatchException) { false }
            }
            gate.countDown()
            assertEquals(1, listOf(a.get(5, TimeUnit.SECONDS), b.get(5, TimeUnit.SECONDS)).count { it })
            assertEquals(state.generation + 1, newRepository(storage).loadState()!!.generation)
            assertEquals(2, storage.writes)
        } finally {
            executor.shutdownNow()
        }
    }
    @Test
    fun corruptEnvelopeDateValidationDoesNotExposeThePrivateMarkerOrCause() {
        val storage = MemoryStorage(Json.encodeToString(term(lesson())).encodeToByteArray())
        val repository = newRepository(storage)
        val valid = repository.migrateTerm()
        val snapshot = valid.snapshot!!
        val privateMarker = "private-corrupt-date-marker"
        val corrupted = valid.copy(snapshot = snapshot.copy(semester = snapshot.semester.copy(
            rows = listOf(snapshot.semester.rows.single().copy(date = privateMarker)),
        )))
        storage.snapshot = Json.encodeToString(corrupted).encodeToByteArray()
        val error = assertThrows(IllegalArgumentException::class.java) { repository.loadState() }
        assertEquals("课表状态格式无效，原资料已保留", error.message)
        assertFalse(error.toString().contains(privateMarker))
        assertNull(error.cause)
        assertThrows(IllegalArgumentException::class.java) {
            repository.migrateLegacy("学期", "Asia/Shanghai", owner)
        }
        assertEquals(0, storage.legacyReads)
        assertEquals(1, storage.writes)
    }
    @Test
    fun legacyAndConfirmedInputParseFailuresUseSafeDiagnostics() {
        val privateMarker = "private-input-date-marker"
        val invalidTerm = term(lesson().copy(date = privateMarker))
        val invalidInputs = listOf(
            Json.encodeToString(invalidTerm).encodeToByteArray(),
            ("{\"private\":\"" + privateMarker + "\",broken}").encodeToByteArray(),
        )
        for (bytes in invalidInputs) {
            val storage = MemoryStorage(bytes)
            val error = assertThrows(IllegalArgumentException::class.java) {
                newRepository(storage).migrateLegacy("学期", "Asia/Shanghai", owner)
            }
            assertEquals("课表内容格式无效，原资料已保留", error.message)
            assertFalse(error.toString().contains(privateMarker))
            assertNull(error.cause)
            assertNull(storage.snapshot)
            assertArrayEquals(bytes, storage.legacy)
        }
        val storage = MemoryStorage()
        val repository = newRepository(storage)
        val previous = repository.migrateTerm()
        val error = assertThrows(IllegalArgumentException::class.java) {
            repository.saveTerm(invalidTerm, previous.generation)
        }
        assertEquals("课表内容格式无效，原资料已保留", error.message)
        assertFalse(error.toString().contains(privateMarker))
        assertNull(error.cause)
        assertEquals(previous, repository.loadState())
    }
    @Test
    fun storageReadIoFailuresRemainUnwrappedAndCannotFallBack() {
        for (failSnapshotRead in listOf(true, false)) {
            val failure = IOException("synthetic storage read failure")
            val storage = object : SemesterSnapshotStorage {
                override fun readSnapshot(): ByteArray? = if (failSnapshotRead) throw failure else null
                override fun readLegacy(): ByteArray? {
                    check(!failSnapshotRead) { "must not fall back after a snapshot read failure" }
                    throw failure
                }
                override fun writeSnapshot(bytes: ByteArray) { error("read failures must not write") }
            }
            val repository = SemesterRepository(storage, owner) { error("read failures must not allocate IDs") }
            if (failSnapshotRead) {
                assertSame(failure, assertThrows(IOException::class.java) { repository.loadState() })
            } else {
                assertNull(repository.loadState())
            }
            assertSame(failure, assertThrows(IOException::class.java) {
                repository.migrateLegacy("学期", "Asia/Shanghai", owner)
            })
        }
    }
}
