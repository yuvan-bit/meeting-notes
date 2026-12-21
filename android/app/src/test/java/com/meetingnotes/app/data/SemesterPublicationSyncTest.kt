package com.meetingnotes.app.data

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class SemesterPublicationSyncTest {
    private val scope = "9001-scope"
    private val term = "synthetic-term"
    private fun obj(value: String) = Json.parseToJsonElement(value) as JsonObject
    private fun operation(id: String = "synthetic-op", expected: Long = 0L) = SemesterPublicationOperation(
        id, expected, semester = obj("""{"title":"合成学期","monday":"2026-12-14","weeks":16,"timezone":"Asia/Shanghai"}"""),
        courses = listOf(SemesterPublicationObject("course", obj("""{"semester_id":"synthetic-term","title":"合成课程"}"""))),
        lessons = listOf(SemesterPublicationObject("lesson", obj("""{"semester_id":"synthetic-term","course_id":"course","date":"2026-12-17","week":1,"period_start":1,"period_end":2}"""))),
    )

    private fun receipt(operation: SemesterPublicationOperation = operation()) = SemesterPublicationReceipt(true,
        SemesterPublicationSnapshot(SEMESTER_PUBLICATION_NAMESPACE, false, term, operation.expectedRevision + 1,
            createdAt = "2026-12-17T01:00:00Z", operationId = operation.operationId, etag = "a".repeat(64),
            semester = operation.semester, courses = operation.courses, lessons = operation.lessons,
            manifest = SemesterPublicationManifest("publication", listOf(
                SemesterPublicationMember("semester", term, operation.expectedRevision + 1)) +
                operation.courses.map { SemesterPublicationMember("course", it.objectId, operation.expectedRevision + 1) } +
                operation.lessons.map { SemesterPublicationMember("lesson", it.objectId, operation.expectedRevision + 1) },
                operation.courses.size, operation.lessons.size)))

    private fun conflict() = SemesterPublicationConflict("revision_conflict",
        SemesterPublicationHeader(term, 3L, "服务器合成学期", courseCount = 1, lessonCount = 1), 3L)

    private class Memory : PersonalSyncPersistence {
        var value: String? = null
        var writeFailure: String? = null
        var readFailure: IOException? = null
        var writes = 0
        override fun read(): String? { readFailure?.let { throw it }; return value }
        override fun write(value: String) {
            writes++
            if (writeFailure == "before") throw IOException("PRIVATE_STORAGE_MARKER")
            this.value = value
            if (writeFailure == "after") throw IOException("PRIVATE_STORAGE_MARKER")
        }
    }

    private inner class Fake : SemesterPublicationTransport {
        override var ownerScope = scope
        var active = true
        var calls = 0
        var guardCalls = 0
        var onGuard: (() -> Unit)? = null
        var sends: suspend (String, SemesterPublicationOperation) -> SemesterPublicationReceipt = { _, op -> receipt(op) }
        override fun requireCurrentSession() { if (!active) throw PersonalSyncSessionChangedException() }
        override fun <T> withCurrentSession(block: () -> T): T {
            guardCalls++
            onGuard?.invoke()
            requireCurrentSession()
            return block()
        }
        override suspend fun publish(semesterId: String, operation: SemesterPublicationOperation): SemesterPublicationReceipt {
            calls++
            return sends(semesterId, operation)
        }
        override suspend fun latest(semesterId: String): SemesterPublicationSnapshot = error("must not download")
        override suspend fun get(semesterId: String, revision: Long): SemesterPublicationSnapshot = error("must not download")
        override suspend fun list(cursor: String?, limit: Int): SemesterPublicationPage = error("must not list")
    }

    private fun store(memory: Memory = Memory()) = SemesterPublicationStore(memory, scope)
    private fun enqueue(store: SemesterPublicationStore, operation: SemesterPublicationOperation = operation(), generation: Long = 1L) =
        store.enqueueConfirmed(term, generation, operation, true)
    private fun failure(block: () -> Unit): Exception {
        try { block() } catch (error: Exception) { return error }
        throw AssertionError("expected failure")
    }

    @Test fun anOperationConfirmedElsewhereStillNeedsEnqueueConfirmation() {
        val store = store()
        assertTrue(failure { store.enqueueConfirmed(term, 1, operation(), false) } is SemesterPublicationStoreException)
        assertNull(store.snapshot().pending)
        assertTrue(failure { store.enqueueConfirmed(term, 1, operation().copy(confirmed = false), true) } is SemesterPublicationStoreException)
    }

    @Test fun sourceGenerationMustIdentifyAnAlreadyCommittedSnapshot() {
        for (generation in listOf(-1L, 0L, PERSONAL_SYNC_MAX_REVISION + 1)) {
            val store = store()
            assertTrue(failure { enqueue(store, generation = generation) } is SemesterPublicationStoreException)
            assertNull(store.snapshot().pending)
        }
        assertEquals(PERSONAL_SYNC_MAX_REVISION, enqueue(store(), generation = PERSONAL_SYNC_MAX_REVISION).sourceGeneration)
    }

    @Test fun enqueueDeepCopiesEveryRequestCollectionAndNestedObject() {
        val map = linkedMapOf<String, JsonElement>("semester_id" to JsonPrimitive(term), "title" to JsonPrimitive("original"))
        val courses = mutableListOf(SemesterPublicationObject("course", JsonObject(map)))
        val op = operation().copy(courses = courses)
        val store = store()
        enqueue(store, op)
        map["title"] = JsonPrimitive("PRIVATE_REPLACEMENT")
        courses.clear()
        val saved = store.snapshot().pending!!.operation
        assertEquals("original", (saved.courses.single().data["title"] as JsonPrimitive).content)
        assertEquals(1, saved.lessons.size)
    }

    @Test fun snapshotsDoNotExposeTheMutableStateCollections() {
        val store = store()
        enqueue(store)
        val escaped = store.snapshot().pending!!.operation
        (escaped.courses as MutableList<SemesterPublicationObject>).clear()
        assertEquals(1, store.snapshot().pending!!.operation.courses.size)
    }

    @Test fun theFullImmutableRequestAndSourceSurviveRestart() {
        val memory = Memory()
        val store = store(memory)
        val pending = enqueue(store, generation = 7)
        assertEquals(pending, SemesterPublicationStore(memory, scope).snapshot().pending)
        assertEquals(7L, pending.sourceGeneration)
        assertTrue(Regex("[a-f0-9]{64}").matches(pending.requestSha256))
    }

    @Test fun anOccupiedSlotCannotBeReplacedEvenByTheSameOperation() {
        val store = store()
        enqueue(store)
        val before = store.snapshot()
        assertTrue(failure { enqueue(store) } is SemesterPublicationSlotOccupiedException)
        assertEquals(before, store.snapshot())
    }

    @Test fun oversizedRequestsNeverEnterTheDurableSlot() {
        val store = store()
        val courses = List(5_000) { SemesterPublicationObject("course-$it",
            obj("""{"semester_id":"synthetic-term","title":"cccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccc"}""")) }
        val op = operation().copy(courses = courses, lessons = emptyList())
        assertTrue(Json.encodeToString(op).toByteArray().size > SEMESTER_PUBLICATION_MAX_REQUEST_BYTES)
        assertTrue(failure { enqueue(store, op) } is SemesterPublicationStoreException)
        assertNull(store.snapshot().pending)
    }

    @Test fun corruptForeignOrUnsupportedFilesNeverBecomeAnEmptyQueue() {
        val memory = Memory()
        enqueue(store(memory))
        val good = memory.value!!
        assertTrue(failure { SemesterPublicationStore(memory, "9002") } is SemesterPublicationStoreException)
        memory.value = "{PRIVATE_CORRUPT_INPUT"
        val corrupt = failure { store(memory) }
        assertTrue(corrupt is SemesterPublicationStoreException)
        assertFalse(corrupt.toString().contains("PRIVATE_CORRUPT_INPUT"))
        memory.value = good.replace("\"version\":1", "\"version\":2")
        assertTrue(failure { store(memory) } is SemesterPublicationStoreException)
    }

    @Test fun alteredRequestHashOrOrphanedPauseIsRejectedOnReopen() {
        val memory = Memory()
        val store = store(memory)
        val pending = enqueue(store)
        val saved = memory.value!!
        memory.value = saved.replace(pending.requestSha256, "0".repeat(64))
        assertTrue(failure { store(memory) } is SemesterPublicationStoreException)
        memory.value = Json.encodeToString(SemesterPublicationState(ownerScope = scope, authenticationPaused = true))
        assertTrue(failure { store(memory) } is SemesterPublicationStoreException)
    }

    @Test fun ordinaryReadIoDoesNotPretendToBeCorruptionOrAnEmptyStore() {
        val memory = Memory()
        val io = IOException("synthetic read failure")
        memory.readFailure = io
        assertSame(io, failure { store(memory) })
    }

    @Test fun failureBeforeAWriteStopsThisInstanceUntilReopen() {
        val memory = Memory().apply { writeFailure = "before" }
        val store = store(memory)
        assertTrue(failure { enqueue(store) } is SemesterPublicationStorageUnavailableException)
        assertTrue(failure { store.snapshot() } is SemesterPublicationStorageUnavailableException)
        assertTrue(failure { enqueue(store) } is SemesterPublicationStorageUnavailableException)
        memory.writeFailure = null
        assertNull(store(memory).snapshot().pending)
    }

    @Test fun aWriteThatCommittedThenThrewCannotBeOverwrittenByOldMemory() {
        val memory = Memory().apply { writeFailure = "after" }
        val store = store(memory)
        assertTrue(failure { enqueue(store) } is SemesterPublicationStorageUnavailableException)
        val written = memory.value
        assertTrue(failure { store.snapshot() } is SemesterPublicationStorageUnavailableException)
        assertTrue(failure { enqueue(store, operation("replacement")) } is SemesterPublicationStorageUnavailableException)
        assertEquals(written, memory.value)
        memory.writeFailure = null
        assertEquals("synthetic-op", store(memory).snapshot().pending!!.operation.operationId)
    }

    @Test fun aCommittedAcknowledgementWithLostDiskReturnIsRecoveredOnReopen() {
        val memory = Memory()
        val store = store(memory)
        val pending = enqueue(store)
        memory.writeFailure = "after"
        assertTrue(failure { store.acknowledge(pending, receipt()) } is SemesterPublicationStorageUnavailableException)
        memory.writeFailure = null
        val reopened = store(memory).snapshot()
        assertNull(reopened.pending)
        assertEquals(pending, reopened.lastSuccess!!.pending)
        assertEquals(receipt(), reopened.lastSuccess!!.receipt)
    }

    @Test fun discardRequiresConfirmationAndTheExactSlotSequence() {
        val store = store()
        val first = enqueue(store)
        assertTrue(failure { store.discardConfirmed(first, false) } is SemesterPublicationStoreException)
        assertEquals(first, store.snapshot().pending)
        assertTrue(store.discardConfirmed(first, true))
        val second = enqueue(store) // Same operation ID and body, distinct durable slot.
        assertTrue(second.slotSequence > first.slotSequence)
        assertFalse(store.discardConfirmed(first, true))
        assertFalse(store.acknowledge(first, receipt()))
        assertFalse(store.recordConflict(first, conflict()))
        assertFalse(store.pauseAuthentication(first))
        assertFalse(store.recordRejected(first, 422))
        assertEquals(second, store.snapshot().pending)
    }

    @Test fun simultaneousEnqueuesHaveExactlyOneWinner() {
        val store = store()
        val start = CountDownLatch(1)
        val pool = Executors.newFixedThreadPool(2)
        try {
            val attempts = (1..2).map { index -> pool.submit<Boolean> {
                start.await()
                try { enqueue(store, operation("op-$index")); true }
                catch (_: SemesterPublicationSlotOccupiedException) { false }
            } }
            start.countDown()
            assertEquals(1, attempts.count { it.get(5, TimeUnit.SECONDS) })
            assertNotNull(store.snapshot().pending)
        } finally { pool.shutdownNow() }
    }

    @Test fun injectedOversizedSavedStateFailsClosedBeforeParsing() {
        val memory = Memory().apply { value = "私".repeat(SEMESTER_PUBLICATION_MAX_STATE_BYTES / 3 + 1) }
        val error = failure { store(memory) }
        assertTrue(error is SemesterPublicationStoreException)
        assertFalse(error.toString().contains("私"))
        assertEquals(0, memory.writes)
    }

    @Test fun anOversizedReceiptCannotClearOrWriteThePendingSlot() {
        val memory = Memory()
        val store = store(memory)
        val pending = enqueue(store)
        val before = memory.value
        val oversized = receipt().let { it.copy(snapshot = it.snapshot.copy(
            createdAt = "x".repeat(SEMESTER_PUBLICATION_MAX_RECEIPT_BYTES))) }
        assertTrue(failure { store.acknowledge(pending, oversized) } is SemesterPublicationStoreException)
        assertEquals(before, memory.value)
        assertEquals(pending, store.snapshot().pending)
    }

    @Test fun invalidSuccessfulReceiptsNeverClearTheConfirmedRequest() {
        val valid = receipt()
        val bad = listOf(
            valid.copy(applied = false),
            valid.copy(snapshot = valid.snapshot.copy(namespace = "personal_objects")),
            valid.copy(snapshot = valid.snapshot.copy(semesterId = "other-term")),
            valid.copy(snapshot = valid.snapshot.copy(operationId = "other-op")),
            valid.copy(snapshot = valid.snapshot.copy(revision = 2)),
            receipt(operation().copy(courses = emptyList(), lessons = emptyList())),
            valid.copy(snapshot = valid.snapshot.copy(courses = listOf(valid.snapshot.courses.single().copy(
                data = obj("""{"semester_id":"synthetic-term","title":"different confirmed course"}"""))))),
        )
        bad.forEach { response ->
            val memory = Memory()
            val store = store(memory)
            val pending = enqueue(store)
            val saved = memory.value
            assertTrue(failure { store.acknowledge(pending, response) } is SemesterPublicationStoreException)
            assertEquals(saved, memory.value)
            assertEquals(pending, store.snapshot().pending)
        }
    }

    @Test fun foreignOrImpossibleConflictsCannotBlockTheSlot() {
        val store = store()
        val pending = enqueue(store)
        val bad = listOf(
            conflict().copy(current = conflict().current!!.copy(semesterId = "another-term")),
            conflict().copy(serverRevision = 2),
            SemesterPublicationConflict("revision_conflict", serverRevision = 0),
            SemesterPublicationConflict("revision_conflict"),
        )
        bad.forEach { assertTrue(failure { store.recordConflict(pending, it) } is SemesterPublicationStoreException) }
        assertNull(store.snapshot().conflict)
        assertEquals(pending, store.snapshot().pending)
    }

    @Test fun priorSuccessSurvivesOtherPendingPauseAndDiscard() {
        val store = store()
        val first = enqueue(store)
        assertTrue(store.acknowledge(first, receipt()))
        val success = store.snapshot().lastSuccess
        val next = enqueue(store, operation("next-op", 1), generation = 2)
        assertTrue(store.pauseAuthentication(next))
        assertEquals(success, store.snapshot().lastSuccess)
        assertTrue(store.discardConfirmed(next, true))
        assertFalse(store.snapshot().authenticationPaused)
        assertEquals(success, store.snapshot().lastSuccess)
        enqueue(store, operation("third-op", 1))
        assertFalse(store.snapshot().authenticationPaused)
        assertEquals(success, store.snapshot().lastSuccess)
    }

    @Test fun aLostServerReplyRestartsWithTheExactSameOperation() = runBlocking {
        val memory = Memory()
        val store = store(memory)
        val pending = enqueue(store, operation(expected = 7), generation = 9)
        val sent = mutableListOf<SemesterPublicationOperation>()
        val lost = Fake().apply { sends = { _, op -> sent += op; throw IOException("PRIVATE_SERVER_RETURN") } }
        assertEquals("retry", SemesterPublicationSync(store, lost).sync().status)
        val reopened = store(memory)
        assertEquals(pending, reopened.snapshot().pending)
        val retried = Fake().apply { sends = { _, op -> sent += op; receipt(op) } }
        assertEquals("published", SemesterPublicationSync(reopened, retried).sync().status)
        assertEquals(listOf(pending.operation, pending.operation), sent)
        assertEquals(1, retried.calls)
        assertNull(reopened.snapshot().pending)
        assertEquals(pending, reopened.snapshot().lastSuccess!!.pending)
    }

    @Test fun revisionConflictIsDurableAndNeverSilentlyRebased() = runBlocking {
        val memory = Memory()
        val store = store(memory)
        val pending = enqueue(store)
        val fake = Fake().apply { sends = { _, _ -> throw SemesterPublicationConflictException(conflict()) } }
        assertEquals("conflict", SemesterPublicationSync(store, fake).sync().status)
        assertEquals(1, fake.guardCalls)
        val reopened = store(memory)
        assertEquals(pending, reopened.snapshot().pending)
        assertEquals(0L, reopened.snapshot().pending!!.operation.expectedRevision)
        assertEquals(conflict(), reopened.snapshot().conflict)
        assertEquals("conflict", SemesterPublicationSync(reopened, fake).sync().status)
        assertEquals(1, fake.calls)
    }

    @Test fun reusedOperationIdConflictIsPreservedWithoutAHeader() = runBlocking {
        val memory = Memory()
        val store = store(memory)
        enqueue(store)
        val conflict = SemesterPublicationConflict("operation_id_reused")
        val fake = Fake().apply { sends = { _, _ -> throw SemesterPublicationConflictException(conflict) } }
        assertEquals("conflict", SemesterPublicationSync(store, fake).sync().status)
        assertEquals(conflict, store(memory).snapshot().conflict)
    }

    @Test fun permanentStatusesAreDurableAndDoNotSendAgain() = runBlocking {
        for (code in listOf(400, 403, 404, 413, 422)) {
            val memory = Memory()
            val store = store(memory)
            val pending = enqueue(store)
            val fake = Fake().apply { sends = { _, _ -> throw PersonalSyncTransportException(code) } }
            assertEquals("rejected", SemesterPublicationSync(store, fake).sync().status)
            val reopened = store(memory)
            assertEquals(pending, reopened.snapshot().pending)
            assertEquals(code, reopened.snapshot().rejectedStatus)
            assertEquals("rejected", SemesterPublicationSync(reopened, fake).sync().status)
            assertEquals(1, fake.calls)
        }
    }

    @Test fun authenticationPauseSurvivesRestartAndRequiresNewConfirmation() = runBlocking {
        val memory = Memory()
        val store = store(memory)
        val pending = enqueue(store)
        val expired = Fake().apply { sends = { _, _ -> throw PersonalSyncTransportException(401) } }
        assertEquals("paused", SemesterPublicationSync(store, expired).sync().status)
        val reopened = store(memory)
        assertTrue(reopened.snapshot().authenticationPaused)
        assertEquals(pending, reopened.snapshot().pending)
        val current = Fake()
        val engine = SemesterPublicationSync(reopened, current)
        assertEquals("paused", engine.sync().status)
        assertEquals("confirmation_required", engine.resumeAfterAuthenticationConfirmed(false).status)
        assertEquals(0, current.calls)
        assertTrue(reopened.snapshot().authenticationPaused)
        assertEquals("published", engine.resumeAfterAuthenticationConfirmed(true).status)
        assertEquals(1, current.calls)
        assertFalse(reopened.snapshot().authenticationPaused)
    }

    @Test fun networkRateLimitAndServerFailuresLeaveTheSameRetryableSlot() = runBlocking {
        val memory = Memory()
        val store = store(memory)
        val pending = enqueue(store)
        val before = memory.value
        val fake = Fake()
        val engine = SemesterPublicationSync(store, fake)
        for (error in listOf(IOException("PRIVATE_NETWORK_ERROR"), PersonalSyncTransportException(429),
            PersonalSyncTransportException(500), PersonalSyncTransportException(503))) {
            fake.sends = { _, _ -> throw error }
            val result = engine.sync()
            assertEquals("retry", result.status)
            assertFalse(result.message!!.contains("PRIVATE"))
            assertEquals(before, memory.value)
            assertEquals(pending, store.snapshot().pending)
        }
    }

    @Test fun cancellationPropagatesWithoutMutatingTheSlot() = runBlocking {
        val memory = Memory()
        val store = store(memory)
        enqueue(store)
        val before = memory.value
        val cancel = CancellationException("synthetic cancellation")
        val fake = Fake().apply { sends = { _, _ -> throw cancel } }
        var thrown: Throwable? = null
        try { SemesterPublicationSync(store, fake).sync() } catch (error: CancellationException) { thrown = error }
        assertSame(cancel, thrown)
        assertEquals(before, memory.value)
    }

    @Test fun aForeignCapturedOwnerNeverSendsOrWrites() = runBlocking {
        val memory = Memory()
        val store = store(memory)
        enqueue(store)
        val before = memory.value
        val fake = Fake().apply { ownerScope = "9002" }
        assertEquals("session_changed", SemesterPublicationSync(store, fake).sync().status)
        assertEquals(0, fake.calls)
        assertEquals(before, memory.value)
    }

    @Test fun switchedSessionsCannotCommitSuccessConflictOrErrorResults() = runBlocking {
        for (code in listOf(200, 409, 401, 422)) {
            val memory = Memory()
            val store = store(memory)
            enqueue(store)
            val before = memory.value
            val fake = Fake().apply { sends = { _, op ->
                active = false
                when (code) {
                    200 -> receipt(op)
                    409 -> throw SemesterPublicationConflictException(conflict())
                    else -> throw PersonalSyncTransportException(code)
                }
            } }
            assertEquals("session_changed", SemesterPublicationSync(store, fake).sync().status)
            assertEquals(before, memory.value)
        }
    }

    @Test fun theSessionIsCheckedInsideTheCommitGuard() = runBlocking {
        val memory = Memory()
        val store = store(memory)
        enqueue(store)
        val before = memory.value
        val fake = Fake().apply { onGuard = { active = false } }
        assertEquals("session_changed", SemesterPublicationSync(store, fake).sync().status)
        assertEquals(1, fake.guardCalls)
        assertEquals(before, memory.value)
    }

    @Test fun oldResultsNeverModifyAReplacementSlotWithTheSameOperation() = runBlocking {
        for (code in listOf(200, 409, 401, 422)) {
            val store = store()
            val original = enqueue(store)
            var replacement: SemesterPublicationPending? = null
            val fake = Fake().apply { sends = { _, op ->
                assertTrue(store.discardConfirmed(original, true))
                replacement = enqueue(store)
                when (code) {
                    200 -> receipt(op)
                    409 -> throw SemesterPublicationConflictException(conflict())
                    else -> throw PersonalSyncTransportException(code)
                }
            } }
            assertEquals("superseded", SemesterPublicationSync(store, fake).sync().status)
            val saved = store.snapshot()
            assertEquals(replacement, saved.pending)
            assertNull(saved.conflict)
            assertNull(saved.rejectedStatus)
            assertNull(saved.lastSuccess)
            assertFalse(saved.authenticationPaused)
        }
    }

    @Test fun concurrentEnginesSharingAStoreSendTheSlotOnce() = runBlocking {
        val store = store()
        enqueue(store)
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val fake = Fake().apply { sends = { _, op -> started.complete(Unit); release.await(); receipt(op) } }
        val first = async { SemesterPublicationSync(store, fake).sync() }
        started.await()
        val second = async { SemesterPublicationSync(store, fake).sync() }
        yield()
        assertEquals(1, fake.calls)
        release.complete(Unit)
        assertEquals("published", first.await().status)
        assertEquals("idle", second.await().status)
        assertEquals(1, fake.calls)
    }

    @Test fun responseWriteFailuresDoNotAllowStaleMemoryToResend() = runBlocking {
        for (code in listOf(200, 409, 401, 422)) for (failureMode in listOf("before", "after")) {
            val memory = Memory()
            val store = store(memory)
            val pending = enqueue(store)
            memory.writeFailure = failureMode
            val fake = Fake().apply { sends = { _, op -> when (code) {
                200 -> receipt(op)
                409 -> throw SemesterPublicationConflictException(conflict())
                else -> throw PersonalSyncTransportException(code)
            } } }
            val engine = SemesterPublicationSync(store, fake)
            assertEquals("storage_unavailable", engine.sync().status)
            assertEquals("storage_unavailable", engine.sync().status)
            assertEquals(1, fake.calls)
            memory.writeFailure = null
            val reopened = store(memory).snapshot()
            if (failureMode == "before") {
                assertEquals(pending, reopened.pending)
                assertNull(reopened.lastSuccess)
                assertNull(reopened.conflict)
                assertNull(reopened.rejectedStatus)
                assertFalse(reopened.authenticationPaused)
            } else when (code) {
                200 -> { assertNull(reopened.pending); assertEquals(pending, reopened.lastSuccess!!.pending) }
                409 -> { assertEquals(pending, reopened.pending); assertEquals(conflict(), reopened.conflict) }
                401 -> { assertEquals(pending, reopened.pending); assertTrue(reopened.authenticationPaused) }
                422 -> { assertEquals(pending, reopened.pending); assertEquals(422, reopened.rejectedStatus) }
            }
        }
    }
}
