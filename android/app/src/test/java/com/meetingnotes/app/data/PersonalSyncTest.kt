package com.meetingnotes.app.data

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.add
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException

class PersonalSyncTest {
    private val scope = "9001"
    private fun data(title: String) = buildJsonObject {
        put("title", title); put("monday", "2026-12-14"); put("weeks", 16); put("timezone", "Asia/Shanghai")
    }
    private fun profileData(name: String) = buildJsonObject {
        putJsonArray("names") { add(name) }
        putJsonArray("class_names") { }
        putJsonArray("course_ids") { }
        putJsonArray("groups") { }
        putJsonArray("roles") { }
        put("effective_from", "2026-01-01T00:00:00Z")
        put("history", JsonNull)
    }
    private fun item(revision: Long, title: String = "remote", id: String = "term", deleted: Boolean = false) =
        PersonalSyncItem(kind = "semester", objectId = id, revision = revision,
            data = if (deleted) null else data(title), createdAt = "2026-12-17T00:00:00Z",
            updatedAt = "2026-12-17T00:00:00Z", deletedAt = if (deleted) "2026-12-17T00:00:00Z" else null)

    private class Memory : PersonalSyncPersistence {
        var value: String? = null
        var failWrite = false
        override fun read() = value
        override fun write(value: String) {
            if (failWrite) throw IOException("synthetic disk failure")
            this.value = value
        }
    }

    private inner class Fake : PersonalSyncTransport {
        override val ownerScope = scope
        var active = true
        var pulls: suspend (Long, String?) -> PersonalSyncPage = { since, _ ->
            PersonalSyncPage(emptyList(), since, null, since)
        }
        var sends: suspend (PersonalSyncOperation) -> PersonalSyncReceipt = { op ->
            PersonalSyncReceipt(true, item(1, id = op.objectId).copy(data = op.data), 1)
        }
        override fun requireCurrentSession() { if (!active) throw PersonalSyncSessionChangedException() }
        override fun <T> withCurrentSession(block: () -> T): T { requireCurrentSession(); return block() }
        override suspend fun submit(operation: PersonalSyncOperation) = sends(operation)
        override suspend fun pull(since: Long, cursor: String?, limit: Int) = pulls(since, cursor)
        override suspend fun get(kind: String, objectId: String) = item(1, id = objectId)
    }

    private fun store(memory: Memory = Memory()): PersonalSyncStore {
        var id = 0
        return PersonalSyncStore(memory, scope) { "op-${++id}" }
    }

    private fun expectFailure(block: () -> Unit) {
        try { block(); fail("expected failure") } catch (_: IllegalArgumentException) {
        } catch (_: IllegalStateException) {
        } catch (_: IOException) { }
    }

    @Test fun unconfirmedDataCannotCreateAnOutbox() {
        val store = store()
        expectFailure { store.editConfirmed("semester", "term", data("draft"), false) }
        assertTrue(store.snapshot().pending.isEmpty())
    }

    @Test fun localEditAndOutboxSurviveRestartTogether() {
        val memory = Memory()
        val store = store(memory)
        store.editConfirmed("semester", "term", data("one"), true)
        val reopened = PersonalSyncStore(memory, scope)
        assertEquals(store.snapshot(), reopened.snapshot())
        assertEquals(reopened.snapshot().local.single().data, reopened.snapshot().pending.single().operation.data)
    }

    @Test fun diskFailureDoesNotExposeUnpersistedEditOrEraseTheOldQueue() {
        val memory = Memory()
        val store = store(memory)
        store.editConfirmed("semester", "term", data("old"), true)
        val before = store.snapshot()
        memory.failWrite = true
        expectFailure { store.editConfirmed("semester", "term", data("new"), true) }
        assertEquals(before, store.snapshot())
        assertEquals(before, PersonalSyncStore(memory, scope).snapshot())
    }

    @Test fun corruptOrForeignStoreNeverFallsBackToAnEmptyQueue() {
        val memory = Memory()
        val store = store(memory)
        store.editConfirmed("semester", "term", data("old"), true)
        expectFailure { PersonalSyncStore(memory, "9002") }
        memory.value = "{broken"
        expectFailure { PersonalSyncStore(memory, scope) }
    }

    @Test fun timeoutRetriesTheExactOperationAfterRestart() = runBlocking {
        val memory = Memory()
        val store = store(memory)
        store.editConfirmed("semester", "term", data("one"), true)
        val sent = mutableListOf<PersonalSyncOperation>()
        val api = Fake().apply { sends = { op -> sent += op; throw IOException("lost response") } }
        assertEquals("retry", PersonalSync(store, api).sync().status)
        val reopened = PersonalSyncStore(memory, scope)
        api.sends = { op ->
            sent += op
            PersonalSyncReceipt(true, item(1).copy(data = op.data), 1)
        }
        assertEquals("ok", PersonalSync(reopened, api).sync().status)
        assertEquals(2, sent.size)
        assertEquals(sent[0], sent[1])
        assertEquals(0L, reopened.snapshot().checkpoint)
    }

    @Test fun acknowledgementRetainsANewerEditAndGivesItAFreshOperation() = runBlocking {
        val store = store()
        store.editConfirmed("semester", "term", data("one"), true)
        val api = Fake()
        var first: PersonalSyncOperation? = null
        api.sends = { op ->
            first = op
            store.editConfirmed("semester", "term", data("two"), true)
            assertEquals(data("one"), store.snapshot().pending.single().operation.data)
            PersonalSyncReceipt(true, item(4).copy(data = op.data), 4)
        }
        assertEquals("more", PersonalSync(store, api).sync(maxOperations = 1).status)
        val snapshot = store.snapshot()
        assertEquals(data("two"), snapshot.local.single().data)
        assertTrue(snapshot.local.single().dirty)
        val next = snapshot.pending.single().operation
        assertNotEquals(first!!.operationId, next.operationId)
        assertEquals(4L, next.baseRevision)
        assertEquals(data("two"), next.data)
    }

    @Test fun lateReceiptNeverDowngradesANewerShadowOrCheckpoint() {
        val store = store()
        store.editConfirmed("semester", "term", data("local"), true)
        val sent = store.nextPending()!!
        store.applyPage(null, 0, PersonalSyncPage(listOf(item(7, "newer")), 7, null, 7))
        store.acknowledge(sent, PersonalSyncReceipt(true, item(3, "local"), 3))
        assertEquals(7L, store.snapshot().shadow.single().revision)
        assertEquals(data("newer"), store.snapshot().local.single().data)
        assertEquals(7L, store.snapshot().checkpoint)
    }

    @Test fun lateReceiptDoesNotRebaseNewEditsOntoAnUnrelatedRemoteVersion() {
        val store = store()
        store.editConfirmed("semester", "term", data("first"), true)
        val sent = store.nextPending()!!
        store.editConfirmed("semester", "term", data("second"), true)
        store.applyPage(null, 0, PersonalSyncPage(listOf(item(7, "other-device")), 7, null, 7))
        store.acknowledge(sent, PersonalSyncReceipt(true, item(3, "first"), 3))
        assertEquals(7L, store.snapshot().shadow.single().revision)
        assertEquals(3L, store.nextPending()!!.operation.baseRevision)
        assertEquals(data("second"), store.snapshot().local.single().data)
    }

    @Test fun conflictPersistsBothSidesAndAllowsIndependentObjectsToContinue() = runBlocking {
        val memory = Memory()
        val store = store(memory)
        store.editConfirmed("semester", "term", data("mine"), true)
        store.editConfirmed("semester", "other", data("other"), true)
        val api = Fake().apply { sends = { op ->
            if (op.objectId == "term") throw PersonalSyncConflictException(
                PersonalSyncConflict("revision_conflict", item(3, "theirs"), 3))
            PersonalSyncReceipt(true, item(4, id = "other").copy(data = op.data), 4)
        } }
        assertEquals("conflict", PersonalSync(store, api).sync().status)
        val restored = PersonalSyncStore(memory, scope).snapshot()
        assertEquals(1, restored.pending.size)
        assertEquals(data("mine"), restored.local.single { it.objectId == "term" }.data)
        assertEquals(data("theirs"), restored.conflicts.single().remote.current!!.data)
        assertEquals(1, restored.conflicts.size)
    }

    @Test fun resolvingAConflictRequiresConfirmationAndANewOperationId() {
        val store = store()
        store.editConfirmed("semester", "term", data("mine"), true)
        val sent = store.nextPending()!!
        store.recordConflict(sent, PersonalSyncConflict("revision_conflict", item(3, "theirs"), 3))
        expectFailure { store.keepLocalConfirmed("semester", "term", false, false) }
        store.keepLocalConfirmed("semester", "term", false, true)
        val op = store.nextPending()!!.operation
        assertEquals(3L, op.baseRevision)
        assertNotEquals(sent.operation.operationId, op.operationId)
        assertEquals(data("mine"), op.data)
        assertTrue(store.snapshot().conflicts.isEmpty())
    }

    @Test fun replacingAConflictWithAPreviewedMergeUsesTheLatestRemoteRevision() {
        val store = store()
        store.editConfirmed("profile", "profile-id", profileData("local"), true)
        val sent = store.nextPending()!!
        store.recordConflict(sent, PersonalSyncConflict("revision_conflict",
            PersonalSyncItem("profile", "profile-id", 7L, profileData("remote")), 7L))
        val merged = profileData("merged")
        expectFailure {
            store.resolveWithConfirmed("profile", "profile-id", merged, restore = false, confirmed = false)
        }
        store.resolveWithConfirmed("profile", "profile-id", merged, restore = false, confirmed = true)
        val next = store.nextPending()!!
        assertNotEquals(sent.operation.operationId, next.operation.operationId)
        assertEquals(7L, next.operation.baseRevision)
        assertEquals(merged, next.operation.data)
        assertTrue(store.snapshot().conflicts.isEmpty())
        assertTrue(store.snapshot().rejected.isEmpty())
    }

    @Test fun resolvingAConflictAgainstARemoteTombstoneRequiresExplicitRestore() {
        val store = store()
        store.editConfirmed("profile", "profile-id", profileData("local"), true)
        val sent = store.nextPending()!!
        store.recordConflict(sent, PersonalSyncConflict("object_deleted",
            PersonalSyncItem("profile", "profile-id", 5L, data = null, deletedAt = "2026-12-17T00:00:00Z"), 5L))
        expectFailure {
            store.resolveWithConfirmed("profile", "profile-id", profileData("merge"),
                restore = false, confirmed = true)
        }
        store.resolveWithConfirmed("profile", "profile-id", profileData("merge"),
            restore = true, confirmed = true)
        assertEquals("restore", store.nextPending()!!.operation.action)
    }

    @Test fun acceptingRemoteIsExplicitAndDoesNotResurrectALateReceipt() {
        val store = store()
        store.editConfirmed("semester", "term", data("mine"), true)
        val sent = store.nextPending()!!
        store.recordConflict(sent, PersonalSyncConflict("revision_conflict", item(3, "theirs"), 3))
        store.acceptRemoteConfirmed("semester", "term", true)
        store.acknowledge(sent, PersonalSyncReceipt(true, item(1, "mine"), 1))
        assertEquals(data("theirs"), store.snapshot().local.single().data)
        assertTrue(store.snapshot().pending.isEmpty())
    }

    @Test fun acceptingRemoteAlsoClearsAnExplicitlyReviewedRejectedDraft() {
        val store = store()
        store.editConfirmed("profile", "profile-id", profileData("local"), true)
        val sent = store.nextPending()!!
        store.recordRejected(sent, 422)
        val remote = PersonalSyncItem("profile", "profile-id", 3L, profileData("remote"))
        store.applyPage(null, 0L, PersonalSyncPage(listOf(remote), 3L, null, 3L))
        store.acceptRemoteConfirmed("profile", "profile-id", confirmed = true)
        assertEquals(remote.data, store.snapshot().local.single().data)
        assertTrue(store.snapshot().pending.isEmpty())
        assertTrue(store.snapshot().rejected.isEmpty())
    }

    @Test fun tombstonesAreDurableAndOrdinaryUpsertsCannotRestoreThem() {
        val memory = Memory()
        val store = store(memory)
        store.applyPage(null, 0, PersonalSyncPage(listOf(item(2, deleted = true)), 2, null, 2))
        expectFailure { store.editConfirmed("semester", "term", data("restore"), true) }
        val reopened = PersonalSyncStore(memory, scope)
        reopened.restoreConfirmed("semester", "term", data("restore"), true)
        assertEquals("restore", reopened.nextPending()!!.operation.action)
        assertEquals(2L, reopened.nextPending()!!.operation.baseRevision)
    }

    @Test fun aRemoteDeleteDoesNotEraseTheLocalConflictDraftOrImplicitlyRestoreIt() {
        val store = store()
        store.editConfirmed("semester", "term", data("mine"), true)
        val pending = store.nextPending()!!
        store.recordConflict(pending, PersonalSyncConflict("object_deleted", item(5, deleted = true), 5))
        expectFailure { store.keepLocalConfirmed("semester", "term", false, true) }
        store.keepLocalConfirmed("semester", "term", true, true)
        assertEquals("restore", store.nextPending()!!.operation.action)
        assertEquals(data("mine"), store.nextPending()!!.operation.data)
    }

    @Test fun aPendingCreateCannotDisappearWhenTheUserDeletesIt() {
        val store = store()
        store.editConfirmed("semester", "term", data("mine"), true)
        val first = store.nextPending()!!
        store.deleteConfirmed("semester", "term", true)
        assertEquals(first, store.nextPending())
        store.acknowledge(first, PersonalSyncReceipt(true, item(1, "mine"), 1))
        assertEquals("delete", store.nextPending()!!.operation.action)
        assertEquals(1L, store.nextPending()!!.operation.baseRevision)
    }

    @Test fun interruptedPagesResumeAtTheSavedCursorWithoutAdvancingCheckpoint() = runBlocking {
        val memory = Memory()
        val store = store(memory)
        val calls = mutableListOf<Pair<Long, String?>>()
        val api = Fake().apply { pulls = { since, cursor ->
            calls += since to cursor
            if (cursor == null) PersonalSyncPage(listOf(item(1)), 3, "page-two", null)
            else throw IOException("network interrupted")
        } }
        assertEquals("retry", PersonalSync(store, api).sync().status)
        assertEquals(0L, store.snapshot().checkpoint)
        val reopened = PersonalSyncStore(memory, scope)
        api.pulls = { since, cursor ->
            calls += since to cursor
            PersonalSyncPage(listOf(item(3, "changed")), 3, null, 3)
        }
        assertEquals("ok", PersonalSync(reopened, api).sync().status)
        assertEquals(0L to "page-two", calls.last())
        assertEquals(3L, reopened.snapshot().checkpoint)
        assertNull(reopened.snapshot().round)
    }

    @Test fun failedPagePersistenceRetainsTheOldCursorAndWatermark() {
        val memory = Memory()
        val store = store(memory)
        store.applyPage(null, 0, PersonalSyncPage(listOf(item(1)), 3, "next", null))
        val before = store.snapshot()
        memory.failWrite = true
        expectFailure { store.applyPage(before.round, 0, PersonalSyncPage(listOf(item(3)), 3, null, 3)) }
        assertEquals(before, store.snapshot())
        assertEquals(before, PersonalSyncStore(memory, scope).snapshot())
    }

    @Test fun changingWatermarkOrRepeatingRevisionCannotAdvanceAPage() {
        val store = store()
        store.applyPage(null, 0, PersonalSyncPage(listOf(item(1)), 4, "next", null))
        val before = store.snapshot()
        expectFailure { store.applyPage(before.round, 0, PersonalSyncPage(listOf(item(3)), 5, null, 5)) }
        expectFailure { store.applyPage(before.round, 0, PersonalSyncPage(listOf(item(1)), 4, null, 4)) }
        assertEquals(before, store.snapshot())
    }

    @Test fun pageBudgetYieldsWithPersistedProgress() = runBlocking {
        val store = store()
        val api = Fake().apply { pulls = { _, _ -> PersonalSyncPage(listOf(item(1)), 3, "next", null) } }
        assertEquals("more", PersonalSync(store, api).sync(maxPages = 1).status)
        assertEquals("next", store.snapshot().round!!.nextCursor)
        assertEquals(0L, store.snapshot().checkpoint)
    }

    @Test fun sessionChangeAfterSubmitCannotApplyTheOldOwnersReply() = runBlocking {
        val store = store()
        store.editConfirmed("semester", "term", data("mine"), true)
        val api = Fake()
        api.sends = { op -> api.active = false; PersonalSyncReceipt(true, item(1).copy(data = op.data), 1) }
        assertEquals("session_changed", PersonalSync(store, api).sync().status)
        assertEquals(1, store.snapshot().pending.size)
        assertTrue(store.snapshot().shadow.isEmpty())
    }

    @Test fun sessionChangeAfterPullCannotSaveTheOldOwnersPage() = runBlocking {
        val store = store()
        val api = Fake()
        api.pulls = { _, _ -> api.active = false; PersonalSyncPage(listOf(item(1)), 1, null, 1) }
        assertEquals("session_changed", PersonalSync(store, api).sync().status)
        assertTrue(store.snapshot().shadow.isEmpty())
        assertEquals(0L, store.snapshot().checkpoint)
    }

    @Test fun unauthorizedResponsePausesDurablyWithoutLosingOperations() = runBlocking {
        val memory = Memory()
        val store = store(memory)
        store.editConfirmed("semester", "term", data("mine"), true)
        val api = Fake().apply { sends = { throw PersonalSyncTransportException(401) } }
        assertEquals("paused", PersonalSync(store, api).sync().status)
        val reopened = PersonalSyncStore(memory, scope)
        assertEquals("authentication", reopened.snapshot().pausedReason)
        assertEquals(1, reopened.snapshot().pending.size)
        var requested = false
        api.pulls = { _, _ -> requested = true; error("must remain paused") }
        assertEquals("paused", PersonalSync(reopened, api).sync().status)
        assertFalse(requested)
    }

    @Test fun equalRevisionWithDifferentContentCannotOverwriteState() {
        val store = store()
        store.editConfirmed("semester", "term", data("mine"), true)
        val op = store.nextPending()!!
        store.applyPage(null, 0, PersonalSyncPage(listOf(item(1, "server")), 1, null, 1))
        val before = store.snapshot()
        expectFailure { store.acknowledge(op, PersonalSyncReceipt(true, item(1, "different"), 1)) }
        assertEquals(before, store.snapshot())
    }

    @Test fun rejectedInputsAreDurablyBlockedWithoutStoppingIndependentObjects() = runBlocking {
        val memory = Memory()
        val store = store(memory)
        store.editConfirmed("semester", "term", data("needs correction"), true)
        store.editConfirmed("semester", "other", data("independent"), true)
        val api = Fake().apply { sends = { op ->
            if (op.objectId == "term") throw PersonalSyncTransportException(422)
            PersonalSyncReceipt(true, item(1, id = "other").copy(data = op.data), 1)
        } }
        assertEquals("needs_review", PersonalSync(store, api).sync().status)
        val reopened = PersonalSyncStore(memory, scope)
        assertEquals(422, reopened.snapshot().rejected.single().statusCode)
        assertNull(reopened.nextPending())
        assertEquals(data("needs correction"), reopened.snapshot().local.single { it.objectId == "term" }.data)
    }

    @Test fun correctingRejectedInputCreatesANewConfirmedRequest() {
        val store = store()
        store.editConfirmed("semester", "term", data("bad"), true)
        val sent = store.nextPending()!!
        store.recordRejected(sent, 422)
        store.editConfirmed("semester", "term", data("fixed"), true)
        assertEquals(sent, store.snapshot().pending.single())
        store.keepLocalConfirmed("semester", "term", false, true)
        assertNotEquals(sent.operation.operationId, store.nextPending()!!.operation.operationId)
        assertEquals(data("fixed"), store.nextPending()!!.operation.data)
        assertTrue(store.snapshot().rejected.isEmpty())
    }

    @Test fun authenticationFailureWithASessionChangeReturnsSafelyWithoutWriting() = runBlocking {
        val store = store()
        store.editConfirmed("semester", "term", data("mine"), true)
        val before = store.snapshot()
        val api = Fake()
        api.sends = { api.active = false; throw PersonalSyncTransportException(401) }
        assertEquals("session_changed", PersonalSync(store, api).sync().status)
        assertEquals(before, store.snapshot())
    }

    @Test fun inabilityToPersistAPauseReturnsRetryAndDoesNotPretendToBePaused() = runBlocking {
        val memory = Memory()
        val store = store(memory)
        store.editConfirmed("semester", "term", data("mine"), true)
        val api = Fake().apply { sends = { memory.failWrite = true; throw PersonalSyncTransportException(401) } }
        assertEquals("retry", PersonalSync(store, api).sync().status)
        assertNull(store.snapshot().pausedReason)
        assertEquals(1, PersonalSyncStore(memory, scope).snapshot().pending.size)
    }

    @Test fun invalidSavedCursorPausesBaselineWithoutDiscardingTheRound() = runBlocking {
        val store = store()
        store.applyPage(null, 0, PersonalSyncPage(listOf(item(1)), 3, "invalidated", null))
        val oldRound = store.snapshot().round
        val api = Fake().apply { pulls = { _, _ -> throw PersonalSyncTransportException(400) } }
        assertEquals("paused", PersonalSync(store, api).sync().status)
        assertEquals("baseline", store.snapshot().pausedReason)
        assertEquals(oldRound, store.snapshot().round)
        assertEquals(0L, store.snapshot().checkpoint)
    }

    @Test fun aNewEditAfterARestoreUsesAnUpsertAfterTheRestoreAcknowledgement() {
        val store = store()
        store.applyPage(null, 0, PersonalSyncPage(listOf(item(1, deleted = true)), 1, null, 1))
        store.restoreConfirmed("semester", "term", data("first"), true)
        val sent = store.nextPending()!!
        store.editConfirmed("semester", "term", data("second"), true)
        store.acknowledge(sent, PersonalSyncReceipt(true, item(2, "first"), 2))
        val next = store.nextPending()!!.operation
        assertEquals("upsert", next.action)
        assertEquals(2L, next.baseRevision)
        assertEquals(data("second"), next.data)
    }

    @Test fun anOldSessionCannotResumeAuthenticationOrDiscardItsPause() = runBlocking {
        val store = store()
        store.pause("authentication")
        val api = Fake().apply { active = false }
        assertEquals("session_changed", PersonalSync(store, api).resumeAfterAuthentication().status)
        assertEquals("authentication", store.snapshot().pausedReason)
    }
}
