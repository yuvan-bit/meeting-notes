package com.meetingnotes.app.personal

import com.meetingnotes.app.data.PersonalSyncItem
import com.meetingnotes.app.data.PersonalSyncOperation
import com.meetingnotes.app.data.PersonalSyncPage
import com.meetingnotes.app.data.PersonalSyncPersistence
import com.meetingnotes.app.data.PersonalSyncReceipt
import com.meetingnotes.app.data.PersonalSyncSessionChangedException
import com.meetingnotes.app.data.PersonalSyncStore
import com.meetingnotes.app.data.PersonalSyncTransport
import com.meetingnotes.app.data.PersonalSyncTransportException
import java.time.LocalDate
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.*
import org.junit.Test

class PersonalProfileSyncControllerTest {
    private val owner = "9001"

    private class Owners(var scope: String) : PersonalProfileOwnerAccess {
        val lock = Any()
        override fun <T> withCurrentOwner(block: (String) -> T): T = synchronized(lock) { block(scope) }
    }

    private class ProfileMemory(private val owners: Owners) : PersonalProfileStorage {
        override val lock = Any()
        private var bytes: ByteArray? = null
        override fun read(): ByteArray? {
            check(Thread.holdsLock(owners.lock) && Thread.holdsLock(lock))
            return bytes?.copyOf()
        }
        override fun write(bytes: ByteArray) {
            check(Thread.holdsLock(owners.lock) && Thread.holdsLock(lock))
            this.bytes = bytes.copyOf()
        }
    }

    private class SyncMemory : PersonalSyncPersistence {
        var text: String? = null
        var writes = 0
        override fun read() = text
        override fun write(value: String) { text = value; writes++ }
    }

    private inner class FakeTransport : PersonalSyncTransport {
        override val ownerScope = owner
        var active = true
        var remote: PersonalSyncItem? = null
        var serverRevision = 0L
        var rejectStatus: Int? = null
        var deactivateAfterPull = false
        val pullKinds = mutableListOf<String>()
        val submitted = mutableListOf<PersonalSyncOperation>()

        override fun requireCurrentSession() {
            if (!active) throw PersonalSyncSessionChangedException()
        }
        override fun <T> withCurrentSession(block: () -> T): T { requireCurrentSession(); return block() }
        override suspend fun submit(operation: PersonalSyncOperation): PersonalSyncReceipt {
            requireCurrentSession()
            submitted += operation
            rejectStatus?.let { throw PersonalSyncTransportException(it) }
            val revision = serverRevision + 1
            val item = PersonalSyncItem("profile", operation.objectId, revision, operation.data)
            remote = item
            serverRevision = revision
            return PersonalSyncReceipt(true, item, revision)
        }
        override suspend fun pull(since: Long, cursor: String?, limit: Int): PersonalSyncPage =
            error("档案入口不能读取未限定范围的同步流")
        override suspend fun pullScoped(
            kind: String, since: Long, cursor: String?, limit: Int,
        ): PersonalSyncPage {
            pullKinds += kind
            requireCurrentSession()
            check(kind == "profile")
            val page = PersonalSyncPage(
                items = listOfNotNull(remote?.takeIf { it.revision > since }), serverRevision = serverRevision,
                checkpointRevision = serverRevision, kindScope = kind,
            )
            if (deactivateAfterPull) active = false
            return page
        }
        override suspend fun get(kind: String, objectId: String): PersonalSyncItem =
            remote?.takeIf { it.kind == kind && it.objectId == objectId } ?: error("not found")
    }

    private data class Harness(
        val profiles: PersonalProfileStore,
        val outbox: PersonalSyncStore,
        val memory: SyncMemory,
        val transport: FakeTransport,
        val controller: PersonalProfileSyncController,
    )

    private fun harness(): Harness {
        val owners = Owners(owner)
        val profiles = PersonalProfileStore(ProfileMemory(owners), owners)
        val memory = SyncMemory()
        val outbox = PersonalSyncStore(memory, owner)
        val transport = FakeTransport()
        return Harness(profiles, outbox, memory, transport,
            PersonalProfileSyncController(profiles, outbox, transport))
    }

    private fun history(
        profileId: String = "local-profile",
        versionId: String = "global-v1",
        name: String = "合成本人",
        from: String? = "2026-01-01T00:00:00Z",
        until: String? = null,
    ) = PersonalProfileHistory(profileId, listOf(PersonalProfileVersion(
        versionId, PersonalProfileFields(names = listOf(name)), from, until,
    )))

    private fun item(objectId: String, revision: Long, data: JsonObject?, deletedAt: String? = null) =
        PersonalSyncItem("profile", objectId, revision, data, deletedAt = deletedAt)

    @Test fun prepareReadsOnlyExplicitProfileScopeAndDoesNotWriteOrChangeLocalProfile() = runBlocking {
        val h = harness()
        val remoteHistory = history("server-profile", "server-v1", "服务器档案")
        h.transport.remote = item("server-profile", 4, PersonalProfileSyncCodec.encode(remoteHistory))
        h.transport.serverRevision = 9

        val prepared = h.controller.prepare()

        assertEquals(listOf("profile"), h.transport.pullKinds)
        assertTrue(h.transport.submitted.isEmpty())
        assertEquals(1, prepared.remoteHistory!!.versions.size)
        assertEquals("server-profile", prepared.targetObjectId)
        assertNull(h.profiles.load().history)
        assertEquals(setOf("profile"), h.outbox.snapshot().shadow.map { it.kind }.toSet())
        assertEquals("profile", h.outbox.snapshot().kindScope)
    }

    @Test fun confirmMergesDisjointIntervalsAndUsesExistingServerId() = runBlocking {
        val h = harness()
        val local = history(versionId = "local-old", name = "旧称", from = "2025-01-01T00:00:00Z",
            until = "2026-01-01T00:00:00Z")
        h.profiles.replaceConfirmed(h.profiles.load(), local, confirmed = true)
        val remote = history("server-profile", "remote-new", "新称", from = "2026-02-01T00:00:00Z")
        h.transport.remote = item("server-profile", 3, PersonalProfileSyncCodec.encode(remote))
        h.transport.serverRevision = 3
        val prepared = h.controller.prepare()

        val applied = h.controller.confirm(prepared, emptyMap())

        assertEquals("server-profile", applied.savedView.history!!.profileId)
        assertEquals(2, applied.savedView.history!!.versions.size)
        assertEquals("server-profile", h.transport.submitted.single().objectId)
        assertEquals("profile", h.transport.submitted.single().kind)
        assertEquals("ok", applied.result!!.status)
    }

    @Test fun overlappingHistoriesRequireAnExplicitPerGroupChoice() = runBlocking {
        val h = harness()
        val local = history(versionId = "local-v1", name = "本机版本")
        h.profiles.replaceConfirmed(h.profiles.load(), local, true)
        val remote = history("server-profile", "remote-v1", "服务器版本")
        h.transport.remote = item("server-profile", 1, PersonalProfileSyncCodec.encode(remote))
        h.transport.serverRevision = 1
        val prepared = h.controller.prepare()

        assertEquals(1, prepared.preview.conflicts.size)
        assertThrows(PersonalProfileSyncException::class.java) {
            runBlocking { h.controller.confirm(prepared, emptyMap()) }
        }
        assertTrue(h.transport.submitted.isEmpty())
        val selected = h.controller.confirm(prepared,
            mapOf(prepared.preview.conflicts.single().id to PersonalProfileMergeChoice.LOCAL))
        assertEquals(listOf("本机版本"), selected.savedView.history!!.versions.single().fields.names)
        assertEquals(1, h.transport.submitted.size)
    }

    @Test fun rejectedRequestIsReplacedOnlyAfterASecondExplicitPreviewAndConfirmation() = runBlocking {
        val h = harness()
        val local = history()
        h.profiles.replaceConfirmed(h.profiles.load(), local, true)
        h.transport.rejectStatus = 422
        val first = h.controller.prepare()
        val failed = h.controller.confirm(first, emptyMap())
        assertEquals("needs_review", failed.result!!.status)
        assertEquals(1, h.outbox.snapshot().rejected.size)
        val firstOperation = h.transport.submitted.single()

        h.transport.rejectStatus = null
        val reviewed = h.controller.prepare()
        val recovered = h.controller.confirm(reviewed, emptyMap())

        assertEquals(2, h.transport.submitted.size)
        assertNotEquals(firstOperation.operationId, h.transport.submitted.last().operationId)
        assertEquals("ok", recovered.result!!.status)
        assertTrue(h.outbox.snapshot().rejected.isEmpty())
    }

    @Test fun matchingRemoteHistoryCanResolveARejectedRequestWithoutAnotherUpload() = runBlocking {
        val h = harness()
        val local = history()
        h.profiles.replaceConfirmed(h.profiles.load(), local, true)
        h.transport.rejectStatus = 422
        h.controller.confirm(h.controller.prepare(), emptyMap())
        val canonical = canonicalPersonalProfileId(owner)
        val matching = local.copy(profileId = canonical)
        h.transport.remote = item(canonical, 1, PersonalProfileSyncCodec.encode(matching))
        h.transport.serverRevision = 1
        h.transport.rejectStatus = null

        val prepared = h.controller.prepare()
        val applied = h.controller.confirm(prepared, emptyMap())

        assertTrue(h.outbox.snapshot().pending.isEmpty())
        assertTrue(h.outbox.snapshot().rejected.isEmpty())
        assertTrue(applied.outboxSaved)
    }

    @Test fun aUniqueLegacyProfileTombstoneIsPreviewedAndRestoredByItsServerId() = runBlocking {
        val h = harness()
        val local = history()
        h.profiles.replaceConfirmed(h.profiles.load(), local, true)
        h.transport.remote = item("legacy-profile", 8, null, deletedAt = "2026-12-17T00:00:00Z")
        h.transport.serverRevision = 8

        val prepared = h.controller.prepare()
        val applied = h.controller.confirm(prepared, emptyMap())

        assertEquals("legacy-profile", applied.savedView.history!!.profileId)
        assertEquals("restore", h.transport.submitted.single().action)
        assertEquals(8L, h.transport.submitted.single().baseRevision)
    }

    @Test fun changedSessionAfterPullNeverAppliesTheOldOwnersPage() = runBlocking {
        val h = harness()
        h.transport.remote = item("server-profile", 1,
            PersonalProfileSyncCodec.encode(history("server-profile")))
        h.transport.serverRevision = 1
        h.transport.deactivateAfterPull = true

        assertThrows(PersonalSyncSessionChangedException::class.java) {
            runBlocking { h.controller.prepare() }
        }
        assertTrue(h.outbox.snapshot().shadow.isEmpty())
        assertEquals(0L, h.outbox.snapshot().checkpoint)
    }

    @Test fun oversizedWireCandidateDoesNotPartiallySaveLocalProfileOrQueueRequest() = runBlocking {
        val h = harness()
        val versions = (0 until 700).map { index ->
            val start = LocalDate.of(2020, 1, 1).plusDays(index.toLong())
            val end = start.plusDays(1)
            PersonalProfileVersion(
                "v$index", PersonalProfileFields(names = listOf("名".repeat(100))),
                "${start}T00:00:00Z", "${end}T00:00:00Z",
            )
        }
        val tooLarge = PersonalProfileHistory("local-profile", versions)
        val initial = h.profiles.replaceConfirmed(h.profiles.load(), tooLarge, true)
        val prepared = h.controller.prepare()

        assertThrows(IllegalArgumentException::class.java) {
            runBlocking { h.controller.confirm(prepared, emptyMap()) }
        }
        assertEquals(initial, h.profiles.load())
        assertTrue(h.outbox.snapshot().pending.isEmpty())
        assertTrue(h.transport.submitted.isEmpty())
    }

    @Test fun staleLocalGenerationCannotBeConfirmedFromAnOldPreview() = runBlocking {
        val h = harness()
        h.profiles.replaceConfirmed(h.profiles.load(), history(), true)
        val prepared = h.controller.prepare()
        h.profiles.replaceConfirmed(prepared.localView, history(versionId = "changed-v1"), true)

        assertThrows(PersonalProfileGenerationMismatchException::class.java) {
            runBlocking { h.controller.confirm(prepared, emptyMap()) }
        }
        assertTrue(h.transport.submitted.isEmpty())
    }
}
