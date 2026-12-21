package com.meetingnotes.app.course

import com.meetingnotes.app.data.*
import com.meetingnotes.app.sync.SemesterPublicationRecoveryResult
import com.meetingnotes.app.sync.recoverConfirmedSemesterPublication
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class SemesterPublicationControllerTest {
    private val owner = "9001"

    private class Session : SemesterOwnerAccess {
        val lock = Any()
        var current = true
        override fun <T> withCurrentOwner(block: (String) -> T): T = synchronized(lock) {
            if (!current) throw SemesterLocalSessionChangedException()
            block("9001")
        }
    }
    private class LocalDisk : SemesterSnapshotStorage {
        var bytes: ByteArray? = null
        var legacyReads = 0
        var writes = 0
        var failBeforeWrite = false
        var failAfterWrite = false
        override fun readSnapshot() = bytes?.copyOf()
        override fun readLegacy(): ByteArray? { legacyReads++; return null }
        override fun writeSnapshot(bytes: ByteArray) {
            if (failBeforeWrite) throw java.io.IOException("private-before-write-marker")
            this.bytes = bytes.copyOf()
            writes++
            if (failAfterWrite) throw java.io.IOException("private-after-write-marker")
        }
    }
    private class QueueDisk(private val session: Session) : PersonalSyncPersistence {
        var text: String? = null
        var writes = 0
        var failAfterWrite = false
        override fun read() = text
        override fun write(value: String) {
            assertTrue("outbox commit must hold captured session lock", Thread.holdsLock(session.lock))
            text = value
            writes++
            if (failAfterWrite) throw java.io.IOException("synthetic uncertain queue write")
        }
    }
    private class Transport(private val session: Session) : SemesterPublicationTransport {
        override var ownerScope = "9001"
        var capturedCurrent = true
        var latestCalls = 0
        var publishCalls = 0
        var getCalls = 0
        var listCalls = 0
        var requestedRevision: Long? = null
        var requestedCursor: String? = null
        var onLatest: suspend (String) -> SemesterPublicationSnapshot = { throw PersonalSyncTransportException(404) }
        var onPublish: suspend (String, SemesterPublicationOperation) -> SemesterPublicationReceipt = { _, _ -> throw PersonalSyncTransportException() }
        var onGet: suspend (String, Long) -> SemesterPublicationSnapshot = { _, _ -> error("unexpected get") }
        var onList: suspend (String?, Int) -> SemesterPublicationPage = { _, _ -> SemesterPublicationPage(emptyList(), complete = true) }
        override fun requireCurrentSession() { if (!capturedCurrent || !session.current) throw PersonalSyncSessionChangedException() }
        override fun <T> withCurrentSession(block: () -> T): T = synchronized(session.lock) {
            requireCurrentSession(); block()
        }
        override suspend fun latest(semesterId: String): SemesterPublicationSnapshot {
            requireCurrentSession(); latestCalls++; return onLatest(semesterId)
        }
        override suspend fun publish(semesterId: String, operation: SemesterPublicationOperation): SemesterPublicationReceipt {
            requireCurrentSession(); publishCalls++; return onPublish(semesterId, operation)
        }
        override suspend fun get(semesterId: String, revision: Long): SemesterPublicationSnapshot {
            requireCurrentSession(); getCalls++; requestedRevision = revision; return onGet(semesterId, revision)
        }
        override suspend fun list(cursor: String?, limit: Int): SemesterPublicationPage {
            requireCurrentSession(); listCalls++; requestedCursor = cursor; return onList(cursor, limit)
        }
    }
    private inner class Fixture {
        val session = Session()
        val disk = LocalDisk()
        var nextId = 0
        val local = SemesterLocalStore(disk, session) { "local-" + ++nextId }
        val queueDisk = QueueDisk(session)
        val queue = SemesterPublicationStore(queueDisk, owner)
        val transport = Transport(session)
        var nextOperation = 0
        var scheduled = 0
        val controller = SemesterPublicationController(queue, local, transport,
            onPendingSaved = { scheduled++ }) { "operation-" + ++nextOperation }
        fun saved() = local.saveConfirmed(local.readCurrent(), term())
        fun pending() = queue.snapshot().pending!!
    }
    private fun term(location: String = "A101") = Semester(1, "2026-12-14", 2,
        listOf(Lesson("合成课程", "2026-12-14", "08:10", "08:55", location, "合成教师", 1)))
    private fun snapshot(): SemesterSnapshot = SemesterSnapshot(1, "remote-semester", "远端学期", "Asia/Shanghai",
        term().copy(version = 2), listOf(SemesterRowIds("remote-course", "remote-lesson")))
    private fun operation(snapshot: SemesterSnapshot, id: String = "remote-operation", base: Long = 0L) =
        (SemesterPublicationBridge.prepare(snapshot, id, base, true) as SemesterPublicationPreparation.Ready).operation
    private fun publication(snapshot: SemesterSnapshot, revision: Long = 1L,
        request: SemesterPublicationOperation = operation(snapshot)): SemesterPublicationSnapshot {
        val members = listOf(SemesterPublicationMember("semester", snapshot.semesterId, revision)) +
            request.courses.map { SemesterPublicationMember("course", it.objectId, revision) } +
            request.lessons.map { SemesterPublicationMember("lesson", it.objectId, revision) }
        return SemesterPublicationSnapshot(SEMESTER_PUBLICATION_NAMESPACE, false, snapshot.semesterId, revision,
            operationId = request.operationId, etag = "a".repeat(64), semester = request.semester,
            courses = request.courses, lessons = request.lessons,
            manifest = SemesterPublicationManifest("publication", members, request.courses.size, request.lessons.size)).validate()
    }
    private fun header(publication: SemesterPublicationSnapshot) = SemesterPublicationHeader(
        publication.semesterId, publication.revision, "远端学期", courseCount = publication.courses.size,
        lessonCount = publication.lessons.size)
    private fun Fixture.remote() = publication(snapshot()).also { value -> transport.onGet = { _, _ -> value } }

    @Test
    fun statusDoesNotRequestNetworkOrMigrateLocalData() {
        val f = Fixture()
        val result = f.controller.status()
        assertEquals("ready", result.status)
        assertNull(result.state!!.pending)
        assertEquals(0, f.disk.legacyReads)
        assertEquals(0, f.disk.writes)
        assertEquals(0, f.transport.latestCalls + f.transport.listCalls + f.transport.getCalls + f.transport.publishCalls)
    }

    @Test
    fun unconfirmedPublishDoesNotReadRemoteOrEnqueue() = runBlocking {
        val f = Fixture()
        assertEquals("confirmation_required", f.controller.publishConfirmed(f.saved(), false).status)
        assertEquals(0, f.transport.latestCalls)
        assertEquals(0, f.queueDisk.writes)
        assertEquals(0, f.scheduled)
    }

    @Test
    fun confirmedRequestIsDurableBeforeRecoveryIsScheduled() = runBlocking {
        val f = Fixture()
        var schedules = 0
        val controller = SemesterPublicationController(f.queue, f.local, f.transport,
            onPendingSaved = {
                schedules++
                assertNotNull(SemesterPublicationStore(f.queueDisk, owner).snapshot().pending)
                assertEquals(0, f.transport.publishCalls)
            }) { "synthetic-confirmed-operation" }
        assertEquals("retry", controller.publishConfirmed(f.saved(), true).status)
        assertEquals(1, schedules)
    }

    @Test
    fun schedulerFailurePreservesSlotAndForegroundAttempt() = runBlocking {
        val f = Fixture()
        val controller = SemesterPublicationController(f.queue, f.local, f.transport,
            onPendingSaved = { throw java.io.IOException("synthetic scheduler failure") })
        assertEquals("retry", controller.publishConfirmed(f.saved(), true).status)
        assertNotNull(f.queue.snapshot().pending)
        assertEquals(1, f.transport.publishCalls)
    }

    @Test
    fun recoveryWithoutPairingOrPendingNeverSendsOrMigrates() = runBlocking {
        assertEquals(SemesterPublicationRecoveryResult.FINISHED,
            recoverConfirmedSemesterPublication(false) { error("must not construct") })
        val f = Fixture()
        assertEquals(SemesterPublicationRecoveryResult.FINISHED,
            recoverConfirmedSemesterPublication(true) { f.controller })
        assertEquals(0, f.disk.legacyReads + f.disk.writes + f.queueDisk.writes)
        assertEquals(0, f.transport.latestCalls + f.transport.publishCalls + f.transport.getCalls + f.transport.listCalls)
        assertEquals(0, f.scheduled)
    }

    @Test
    fun recoveryAfterRestartSendsOnlyFrozenRequestAndDoesNotAdopt() = runBlocking {
        val f = Fixture()
        val saved = f.saved()
        assertEquals("retry", f.controller.publishConfirmed(saved, true).status)
        val pending = f.pending()
        val newer = f.local.saveConfirmed(saved, term("B202"))
        val restarted = SemesterPublicationStore(f.queueDisk, owner)
        val controller = SemesterPublicationController(restarted, f.local, f.transport)
        f.transport.onPublish = { id, request ->
            assertEquals(pending.semesterId, id)
            assertEquals(pending.operation, request)
            SemesterPublicationReceipt(true, publication(saved.snapshot!!, 1L, request))
        }
        assertEquals(SemesterPublicationRecoveryResult.FINISHED,
            recoverConfirmedSemesterPublication(true) { controller })
        assertNull(restarted.snapshot().pending)
        assertEquals(pending, restarted.snapshot().lastSuccess!!.pending)
        assertEquals(newer, f.local.readCurrent())
        assertEquals(1, f.transport.latestCalls)
        assertEquals(2, f.transport.publishCalls)
        assertEquals(0, f.transport.getCalls + f.transport.listCalls)
        assertEquals(1, f.scheduled)
    }

    @Test
    fun temporaryRecoveryFailureKeepsExactSlotForBackoff() = runBlocking {
        val f = Fixture()
        f.controller.publishConfirmed(f.saved(), true)
        val before = f.queue.snapshot()
        assertEquals(SemesterPublicationRecoveryResult.RETRY,
            recoverConfirmedSemesterPublication(true) { f.controller })
        assertEquals(before, f.queue.snapshot())
        assertEquals(1, f.transport.latestCalls)
        assertEquals(2, f.transport.publishCalls)
        assertEquals(1, f.scheduled)
    }

    @Test
    fun recoveryHonorsAuthenticationRejectionAndConflictStops() = runBlocking {
        for (status in listOf(401, 403, 404, 422, 409)) {
            val f = Fixture()
            f.transport.onPublish = { id, _ ->
                if (status == 409) throw SemesterPublicationConflictException(SemesterPublicationConflict(
                    "revision_conflict", SemesterPublicationHeader(id, 1L, "合成远端", courseCount = 1, lessonCount = 1), 1L))
                throw PersonalSyncTransportException(status)
            }
            f.controller.publishConfirmed(f.saved(), true)
            val before = f.queue.snapshot()
            assertEquals(SemesterPublicationRecoveryResult.FINISHED,
                recoverConfirmedSemesterPublication(true) { f.controller })
            assertEquals(before, f.queue.snapshot())
            assertEquals(1, f.transport.publishCalls)
            assertEquals(1, f.transport.latestCalls)
        }
    }

    @Test
    fun recoveryRejectsSessionChangesAndDoesNotScheduleAgain() = runBlocking {
        val f = Fixture()
        f.controller.publishConfirmed(f.saved(), true)
        val before = f.queue.snapshot()
        f.session.current = false
        assertEquals(SemesterPublicationRecoveryResult.FINISHED,
            recoverConfirmedSemesterPublication(true) { f.controller })
        assertEquals(before, f.queue.snapshot())
        assertEquals(1, f.transport.publishCalls)
        assertEquals(1, f.scheduled)
    }

    @Test
    fun recoveryStopsAfterAnUncertainAcknowledgementWrite() = runBlocking {
        val f = Fixture()
        val saved = f.saved()
        f.controller.publishConfirmed(saved, true)
        f.queueDisk.failAfterWrite = true
        f.transport.onPublish = { _, request -> SemesterPublicationReceipt(true, publication(saved.snapshot!!, 1L, request)) }
        assertEquals(SemesterPublicationRecoveryResult.FINISHED,
            recoverConfirmedSemesterPublication(true) { f.controller })
        assertEquals(SemesterPublicationRecoveryResult.FINISHED,
            recoverConfirmedSemesterPublication(true) { f.controller })
        assertEquals(2, f.transport.publishCalls)
    }

    @Test
    fun recoveryPropagatesCancellationAndClassifiesConstructionFailures() = runBlocking {
        val cancellation = CancellationException("synthetic cancellation")
        try {
            recoverConfirmedSemesterPublication(true) { throw cancellation }
            fail("cancellation must propagate")
        } catch (caught: CancellationException) { assertSame(cancellation, caught) }
        for (status in listOf(0, 408, 429, 500, 503)) {
            assertEquals(SemesterPublicationRecoveryResult.RETRY,
                recoverConfirmedSemesterPublication(true) { throw PersonalSyncTransportException(status) })
        }
        for (status in listOf(301, 401, 403, 404, 422)) {
            assertEquals(SemesterPublicationRecoveryResult.FINISHED,
                recoverConfirmedSemesterPublication(true) { throw PersonalSyncTransportException(status) })
        }
        assertEquals(SemesterPublicationRecoveryResult.FINISHED,
            recoverConfirmedSemesterPublication(true) { throw SemesterPublicationStoreException() })
        assertEquals(SemesterPublicationRecoveryResult.FINISHED,
            recoverConfirmedSemesterPublication(true) { throw SemesterPublicationStorageUnavailableException() })
    }

    @Test
    fun staleOrForgedDisplayedViewCannotPublish() = runBlocking {
        val f = Fixture()
        val old = f.saved()
        f.local.saveConfirmed(old, term("B202"))
        assertEquals("local_changed", f.controller.publishConfirmed(old, true).status)
        val current = f.local.readCurrent()
        val forged = current.copy(snapshot = current.snapshot!!.copy(title = "未保存标题"))
        assertEquals("local_changed", f.controller.publishConfirmed(forged, true).status)
        assertEquals(0, f.transport.latestCalls)
        assertEquals(0, f.queueDisk.writes)
    }

    @Test
    fun latestReadCannotRaceANewLocalSaveIntoTheQueue() = runBlocking {
        val f = Fixture()
        val old = f.saved()
        f.transport.onLatest = { f.local.saveConfirmed(old, term("B202")); throw PersonalSyncTransportException(404) }
        assertEquals("local_changed", f.controller.publishConfirmed(old, true).status)
        assertEquals(0, f.queueDisk.writes)
        assertEquals(0, f.transport.publishCalls)
    }
    @Test
    fun latest404AllowsBaseZeroButPost404KeepsTheRejectedSlot() = runBlocking {
        val f = Fixture()
        val saved = f.saved()
        f.transport.onPublish = { _, request ->
            assertEquals(0L, request.expectedRevision)
            throw PersonalSyncTransportException(404)
        }
        val result = f.controller.publishConfirmed(saved, true)
        assertEquals("rejected", result.status)
        assertEquals(404, result.state!!.rejectedStatus)
        assertEquals(saved.generation, f.pending().sourceGeneration)
        assertEquals(0L, f.pending().operation.expectedRevision)
        assertEquals(saved, f.local.readCurrent())
        assertEquals("rejected", f.controller.retry().status)
        assertEquals(1, f.transport.publishCalls)
    }

    @Test
    fun latestErrorsOtherThan404NeverCreateAnEmptyBaseOrQueue() = runBlocking {
        for (status in listOf(401, 403, 409, 422, 500)) {
            val f = Fixture()
            f.transport.onLatest = { throw PersonalSyncTransportException(status) }
            assertEquals("request_failed", f.controller.publishConfirmed(f.saved(), true).status)
            assertEquals(0, f.queueDisk.writes)
            assertEquals(0, f.transport.publishCalls)
        }
    }

    @Test
    fun existingRemoteRevisionIsUsedOnceAndSuccessDoesNotAdoptRemote() = runBlocking {
        val f = Fixture()
        val saved = f.saved()
        val localSnapshot = saved.snapshot!!
        f.transport.onLatest = { publication(localSnapshot, 7L) }
        f.transport.onPublish = { _, request ->
            assertEquals(7L, request.expectedRevision)
            SemesterPublicationReceipt(true, publication(localSnapshot, 8L, request))
        }
        val result = f.controller.publishConfirmed(saved, true)
        assertEquals("published", result.status)
        assertNull(result.state!!.pending)
        assertEquals(8L, result.state.lastSuccess!!.receipt.snapshot.revision)
        assertEquals(saved, f.local.readCurrent())
        assertEquals(1, f.transport.publishCalls)
    }

    @Test
    fun occupiedSlotCannotBeReplacedByANewConfirmation() = runBlocking {
        val f = Fixture()
        val saved = f.saved()
        assertEquals("retry", f.controller.publishConfirmed(saved, true).status)
        val pending = f.pending()
        val changed = f.local.saveConfirmed(saved, term("B202"))
        val result = f.controller.publishConfirmed(changed, true)
        assertEquals("slot_occupied", result.status)
        assertEquals(pending, f.pending())
        assertEquals(1, f.transport.latestCalls)
        assertEquals(1, f.transport.publishCalls)
    }

    @Test
    fun conflictPreservesExactRequestAndDoesNotAutomaticallyReadANewBase() = runBlocking {
        val f = Fixture()
        val saved = f.saved()
        f.transport.onPublish = { semesterId, _ ->
            throw SemesterPublicationConflictException(SemesterPublicationConflict("revision_conflict",
                SemesterPublicationHeader(semesterId, 1L, "合成学期", courseCount = 1, lessonCount = 1), 1L))
        }
        assertEquals("conflict", f.controller.publishConfirmed(saved, true).status)
        val pending = f.pending()
        assertEquals("conflict", f.controller.retry().status)
        assertEquals(pending, f.pending())
        assertNotNull(f.queue.snapshot().conflict)
        assertEquals(1, f.transport.latestCalls)
        assertEquals(1, f.transport.publishCalls)
        assertEquals(saved, f.local.readCurrent())
    }

    @Test
    fun retryUsesTheSameOperationIdAndFrozenContent() = runBlocking {
        val f = Fixture()
        val saved = f.saved()
        assertEquals("retry", f.controller.publishConfirmed(saved, true).status)
        val pending = f.pending()
        f.local.saveConfirmed(saved, term("B202"))
        f.transport.onPublish = { _, request -> assertEquals(pending.operation, request); throw PersonalSyncTransportException() }
        assertEquals("retry", f.controller.retry().status)
        assertEquals(pending, f.pending())
        assertEquals(1, f.transport.latestCalls)
        assertEquals(2, f.transport.publishCalls)
    }

    @Test
    fun changedSessionDuringLatestCannotEnqueueOrPublish() = runBlocking {
        val f = Fixture()
        val saved = f.saved()
        f.transport.onLatest = { f.session.current = false; throw PersonalSyncTransportException(404) }
        assertEquals("session_changed", f.controller.publishConfirmed(saved, true).status)
        assertEquals(0, f.queueDisk.writes)
        assertEquals(0, f.transport.publishCalls)
    }

    @Test
    fun changedSessionDuringPublishCannotAcknowledgeTheQueuedRequest() = runBlocking {
        val f = Fixture()
        val saved = f.saved()
        f.transport.onPublish = { _, request ->
            f.session.current = false
            SemesterPublicationReceipt(true, publication(saved.snapshot!!, 1L, request))
        }
        assertEquals("session_changed", f.controller.publishConfirmed(saved, true).status)
        assertNotNull(f.queue.snapshot().pending)
        assertNull(f.queue.snapshot().lastSuccess)
        assertEquals(1, f.queueDisk.writes)
    }
    @Test
    fun realListPageKeepsCursorAndCompletionWithoutInventingAnEmptyPage() = runBlocking {
        val f = Fixture()
        val remote = f.remote()
        val page = SemesterPublicationPage(listOf(header(remote)), "next-real-cursor", false)
        f.transport.onList = { cursor, limit ->
            assertEquals("incoming-cursor", cursor)
            assertEquals(25, limit)
            page
        }
        val result = f.controller.list("incoming-cursor", 25)
        assertEquals("listed", result.status)
        assertEquals(page, result.page)
        assertEquals("next-real-cursor", result.page!!.nextCursor)
        assertFalse(result.page.complete)
        assertEquals(0, f.disk.writes + f.queueDisk.writes)
    }

    @Test
    fun list404IsUnavailableAndDoesNotReturnAnEmptySuccessPage() = runBlocking {
        val f = Fixture()
        f.transport.onList = { _, _ -> throw PersonalSyncTransportException(404) }
        val result = f.controller.list()
        assertEquals("unavailable", result.status)
        assertNull(result.page)
        assertEquals(0, f.queueDisk.writes)
    }

    @Test
    fun previewUsesTheImmutableHeaderRevisionAndNeverAutomaticallyAdopts() = runBlocking {
        val f = Fixture()
        val saved = f.saved()
        val remote = f.remote()
        val writes = f.disk.writes
        val result = f.controller.preview(header(remote))
        assertEquals("preview", result.status)
        assertEquals(remote.revision, f.transport.requestedRevision)
        assertEquals(0, f.transport.latestCalls)
        assertEquals(saved, result.candidate!!.localView)
        assertEquals(saved, f.local.readCurrent())
        assertEquals(writes, f.disk.writes)
        assertEquals(0, f.queueDisk.writes)
    }

    @Test
    fun localChangeDuringRemoteFetchRejectsTheLatePreview() = runBlocking {
        val f = Fixture()
        val saved = f.saved()
        val remote = f.remote()
        f.transport.onGet = { _, _ -> f.local.saveConfirmed(saved, term("B202")); remote }
        val result = f.controller.preview(header(remote))
        assertEquals("local_changed", result.status)
        assertNull(result.candidate)
        assertEquals("B202", f.local.readCurrent().snapshot!!.semester.rows.single().location)
    }

    @Test
    fun sessionChangeDuringFetchRejectsTheLatePreviewAndList() = runBlocking {
        for (list in listOf(false, true)) {
            val f = Fixture()
            val remote = f.remote()
            val result = if (list) {
                f.transport.onList = { _, _ ->
                    f.session.current = false
                    SemesterPublicationPage(listOf(header(remote)), complete = true)
                }
                f.controller.list()
            } else {
                f.transport.onGet = { _, _ -> f.session.current = false; remote }
                f.controller.preview(header(remote))
            }
            assertEquals("session_changed", result.status)
            assertNull(result.candidate)
            assertNull(result.page)
            assertEquals(0, f.disk.writes + f.queueDisk.writes)
        }
    }

    @Test
    fun candidateRequiresConfirmationAndItsOriginalController() = runBlocking {
        val f = Fixture()
        val remote = f.remote()
        val candidate = f.controller.preview(header(remote)).candidate!!
        assertEquals("confirmation_required", f.controller.adoptConfirmed(candidate, false).status)
        val other = SemesterPublicationController(f.queue, f.local, f.transport)
        assertEquals("invalid_candidate", other.adoptConfirmed(candidate, true).status)
        assertEquals(0, f.disk.writes)
        assertNull(f.local.readCurrent().snapshot)
    }

    @Test
    fun staleLocalGenerationOrChangedSessionCannotAdoptTheEarlierCandidate() = runBlocking {
        for (changeSession in listOf(false, true)) {
            val f = Fixture()
            val saved = f.saved()
            val remote = f.remote()
            val candidate = f.controller.preview(header(remote)).candidate!!
            if (changeSession) f.session.current = false else f.local.clearConfirmed(saved)
            val writes = f.disk.writes
            val result = f.controller.adoptConfirmed(candidate, true)
            assertEquals(if (changeSession) "session_changed" else "local_changed", result.status)
            assertNull(result.localView)
            assertEquals(writes, f.disk.writes)
        }
    }

    @Test
    fun adoptedRemoteIdsArePreservedAndAnExistingPublishSlotIsNotCleared() = runBlocking {
        val f = Fixture()
        val saved = f.saved()
        assertEquals("retry", f.controller.publishConfirmed(saved, true).status)
        val pending = f.pending()
        val remote = f.remote()
        val candidate = f.controller.preview(header(remote)).candidate!!
        val result = f.controller.adoptConfirmed(candidate, true)
        assertEquals("adopted", result.status)
        assertEquals(snapshot(), result.localView!!.snapshot)
        assertEquals(saved.generation + 1, result.localView.generation)
        assertEquals(result.localView, f.local.readCurrent())
        assertEquals(pending, f.pending())
    }

    @Test
    fun emptyLocalGenerationZeroCanAdoptWithoutMigratingOrReadingLegacy() = runBlocking {
        val f = Fixture()
        val remote = f.remote()
        val candidate = f.controller.preview(header(remote)).candidate!!
        assertEquals(0L, candidate.localView.generation)
        val result = f.controller.adoptConfirmed(candidate, true)
        assertEquals("adopted", result.status)
        assertEquals(1L, result.localView!!.generation)
        assertEquals(snapshot(), result.localView.snapshot)
        assertEquals(0, f.disk.legacyReads)
    }

    @Test
    fun uncertainQueueCannotHideASuccessfulIndependentLocalAdoption() = runBlocking {
        val f = Fixture()
        val saved = f.saved()
        f.queueDisk.failAfterWrite = true
        val rejected = f.controller.publishConfirmed(saved, true)
        assertEquals("storage_unavailable", rejected.status)
        assertTrue(rejected.message.contains("重启应用"))
        val remote = f.remote()
        val candidate = f.controller.preview(header(remote)).candidate!!
        val adopted = f.controller.adoptConfirmed(candidate, true)
        assertEquals("adopted", adopted.status)
        assertEquals(snapshot(), adopted.localView!!.snapshot)
        assertEquals(adopted.localView, f.local.readCurrent())
    }

    @Test
    fun adoptionWriteFailureBeforeCommitRequiresLeavingTheTimetableToVerify() = runBlocking {
        val f = Fixture()
        val saved = f.saved()
        val remote = f.remote()
        val candidate = f.controller.preview(header(remote)).candidate!!
        f.disk.failBeforeWrite = true
        val writes = f.disk.writes
        val result = f.controller.adoptConfirmed(candidate, true)
        assertEquals("local_storage_unavailable", result.status)
        assertTrue(result.message.contains("退出课表后重新进入"))
        assertFalse(result.message.contains("private-before-write-marker"))
        assertFalse(result.message.contains("原资料已保留"))
        assertNull(result.localView)
        assertEquals(writes, f.disk.writes)
        assertEquals(saved, f.local.readCurrent())
        assertEquals(0, f.queueDisk.writes)
    }

    @Test
    fun adoptionWriteFailureAfterCommitNeverClaimsThatTheOldTimetableWasPreserved() = runBlocking {
        val f = Fixture()
        val saved = f.saved()
        val remote = f.remote()
        val candidate = f.controller.preview(header(remote)).candidate!!
        f.disk.failAfterWrite = true
        val result = f.controller.adoptConfirmed(candidate, true)
        assertEquals("local_storage_unavailable", result.status)
        assertTrue(result.message.contains("是否已替换"))
        assertTrue(result.message.contains("退出课表后重新进入"))
        assertFalse(result.message.contains("private-after-write-marker"))
        assertFalse(result.message.contains("原资料已保留"))
        assertNull(result.localView)
        val committed = f.local.readCurrent()
        assertEquals(snapshot(), committed.snapshot)
        assertEquals(saved.generation + 1, committed.generation)
        f.disk.failAfterWrite = false
        assertEquals("local_changed", f.controller.adoptConfirmed(candidate, true).status)
        assertEquals(committed, f.local.readCurrent())
        assertEquals(0, f.queueDisk.writes)
    }

    @Test
    fun discardRequiresConfirmationAndTheExactDisplayedSlot() = runBlocking {
        val f = Fixture()
        val view = f.saved()
        f.controller.publishConfirmed(view, true)
        val first = f.pending()
        assertEquals("confirmation_required", f.controller.discardConfirmed(first, false).status)
        assertEquals(first, f.pending())
        assertEquals("discarded", f.controller.discardConfirmed(first, true).status)
        f.controller.publishConfirmed(view, true)
        val next = f.pending()
        assertNotEquals(first.operation.operationId, next.operation.operationId)
        assertEquals("superseded", f.controller.discardConfirmed(first, true).status)
        assertEquals(next, f.pending())
        assertEquals(view, f.local.readCurrent())
    }

    @Test
    fun authenticationResumeRequiresConfirmationAndRetriesTheFrozenSlot() = runBlocking {
        val f = Fixture()
        f.transport.onPublish = { _, _ -> throw PersonalSyncTransportException(401) }
        assertEquals("paused", f.controller.publishConfirmed(f.saved(), true).status)
        val pending = f.pending()
        assertEquals("confirmation_required", f.controller.resumeAuthenticationConfirmed(false).status)
        assertTrue(f.queue.snapshot().authenticationPaused)
        assertEquals(1, f.transport.publishCalls)
        f.transport.onPublish = { _, request -> assertEquals(pending.operation, request); throw PersonalSyncTransportException() }
        assertEquals("retry", f.controller.resumeAuthenticationConfirmed(true).status)
        assertFalse(f.queue.snapshot().authenticationPaused)
        assertEquals(pending, f.pending())
        assertEquals(2, f.transport.publishCalls)
    }

    @Test
    fun sessionOwnerMismatchAndPrivateFailureMessagesCannotEscapeTheBoundary() = runBlocking {
        val f = Fixture()
        f.transport.ownerScope = "9002"
        assertEquals("session_changed", f.controller.status().status)
        assertEquals("session_changed", f.controller.list().status)
        assertEquals(0, f.transport.listCalls)
        f.transport.ownerScope = owner
        val privateMarker = "private-body-marker"
        f.transport.onList = { _, _ -> error(privateMarker) }
        val result = f.controller.list()
        assertEquals("request_failed", result.status)
        assertFalse(result.message.contains(privateMarker))
        assertNull(result.page)
    }

    @Test
    fun invalidManifestNeverProducesAnAdoptableCandidate() = runBlocking {
        val f = Fixture()
        val valid = f.remote()
        f.transport.onGet = { _, _ -> valid.copy(manifest = valid.manifest.copy(lessonCount = 0)) }
        val result = f.controller.preview(header(valid))
        assertEquals("invalid_data", result.status)
        assertNull(result.candidate)
        assertEquals(0, f.disk.writes)
    }

    @Test
    fun coroutineCancellationIsNotConvertedToASafeSuccessOrRetry() {
        val f = Fixture()
        f.transport.onList = { _, _ -> throw CancellationException("synthetic cancellation") }
        assertThrows(CancellationException::class.java) { runBlocking { f.controller.list() } }
    }
    @Test
    fun invalidatedCapturedTransportCannotCommitWhileTheLocalOwnerRemainsPaired() = runBlocking {
        for (adopt in listOf(false, true)) {
            val f = Fixture()
            val saved = f.saved()
            val result = if (adopt) {
                val remote = f.remote()
                val candidate = f.controller.preview(header(remote)).candidate!!
                f.transport.capturedCurrent = false
                f.controller.adoptConfirmed(candidate, true)
            } else {
                f.transport.onLatest = {
                    f.transport.capturedCurrent = false
                    throw PersonalSyncTransportException(404)
                }
                f.controller.publishConfirmed(saved, true)
            }
            assertEquals("session_changed", result.status)
            assertEquals(saved, f.local.readCurrent())
            assertEquals(0, f.queueDisk.writes)
        }
    }
}
