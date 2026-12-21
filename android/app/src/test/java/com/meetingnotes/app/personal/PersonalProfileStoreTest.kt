package com.meetingnotes.app.personal

import java.io.IOException
import java.time.Instant
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class PersonalProfileStoreTest {
    private val owner = "9001"
    private val otherOwner = "9002"

    private class Owners(var owner: String, var paired: Boolean = true) : PersonalProfileOwnerAccess {
        val lock = Any()
        override fun <T> withCurrentOwner(block: (String) -> T): T = synchronized(lock) {
            if (!paired || owner.isBlank()) throw PersonalProfileSessionChangedException()
            block(owner)
        }
    }

    private class Storage(private val owners: Owners) : PersonalProfileStorage {
        override val lock = Any()
        var bytes: ByteArray? = null
        var reads = 0
        var writes = 0
        var failRead = false
        var failBeforeWrite = false
        var failAfterWrite = false
        var alterAfterWrite = false
        var disappearAfterWrite = false
        var failReadAfterWrite = false
        private fun assertLocks() {
            assertTrue("owner lock must wrap all storage I/O", Thread.holdsLock(owners.lock))
            assertTrue("storage lock must wrap all storage I/O", Thread.holdsLock(lock))
        }
        override fun read(): ByteArray? {
            assertLocks()
            reads++
            if (failRead) throw IOException("synthetic read error")
            return bytes?.copyOf()
        }
        override fun write(bytes: ByteArray) {
            assertLocks()
            if (failBeforeWrite) throw IOException("synthetic pre-commit error")
            writes++
            this.bytes = when {
                disappearAfterWrite -> null
                alterAfterWrite -> "{}".encodeToByteArray()
                else -> bytes.copyOf()
            }
            if (failReadAfterWrite) failRead = true
            if (failAfterWrite) throw IOException("synthetic post-commit error")
        }
    }

    private fun history(name: String = "本人") = PersonalProfileHistory(
        "profile-1", listOf(PersonalProfileVersion("global-1", PersonalProfileFields(names = listOf(name)))),
        listOf(PersonalSourceProfileVersion("source-version-1", "server-source-1",
            PersonalSourceProfileFields(names = null, groups = emptyList(), everyone = false))),
    )

    @Test
    fun constructionAndLoadHaveNoMigrationIdentityAllocationOrWrites() {
        val owners = Owners(owner)
        val storage = Storage(owners)
        val store = PersonalProfileStore(storage, owners)
        assertEquals(0, storage.reads)
        assertEquals(PersonalProfileView(owner, 0, null), store.load())
        assertEquals(0, storage.writes)
        assertNull(storage.bytes)
    }

    @Test
    fun firstConfirmedSaveIsDurableAndCanBeReopenedWithExactHistory() {
        val owners = Owners(owner)
        val storage = Storage(owners)
        val store = PersonalProfileStore(storage, owners)
        val saved = store.replaceConfirmed(store.load(), history(), confirmed = true)
        assertEquals(PersonalProfileView(owner, 1, history()), saved)
        assertEquals(saved, PersonalProfileStore(storage, owners).load())
        assertEquals(saved, store.requireCurrent(saved))
        assertEquals(1, storage.writes)
        val fields = saved.history!!.sourceVersions.single().fields
        assertNull(fields.names)
        assertEquals(emptyList<String>(), fields.groups)
        assertEquals(false, fields.everyone)
    }

    @Test
    fun clearIsPersistentAndNeverResetsGenerationToZero() {
        val owners = Owners(owner)
        val storage = Storage(owners)
        val store = PersonalProfileStore(storage, owners)
        val saved = store.replaceConfirmed(store.load(), history(), true)
        val cleared = store.clearConfirmed(saved, true)
        assertEquals(PersonalProfileView(owner, 2, null), cleared)
        assertEquals(cleared, PersonalProfileStore(storage, owners).load())
        assertEquals(3L, store.replaceConfirmed(cleared, history("新"), true).generation)
        assertEquals(3, storage.writes)
    }

    @Test
    fun clearingNeverCreatedStateAlsoLeavesAPersistentEnvelope() {
        val owners = Owners(owner)
        val storage = Storage(owners)
        val store = PersonalProfileStore(storage, owners)
        val cleared = store.clearConfirmed(store.load(), true)
        assertEquals(PersonalProfileView(owner, 1, null), cleared)
        assertEquals(cleared, PersonalProfileStore(storage, owners).load())
        assertTrue(storage.bytes!!.isNotEmpty())
    }

    @Test
    fun unconfirmedSaveAndClearPerformNoIo() {
        val owners = Owners(owner)
        val storage = Storage(owners)
        val store = PersonalProfileStore(storage, owners)
        val view = PersonalProfileView(owner, 0, null)
        assertThrows(IllegalArgumentException::class.java) { store.replaceConfirmed(view, history(), false) }
        assertThrows(IllegalArgumentException::class.java) { store.clearConfirmed(view, false) }
        assertEquals(0, storage.reads)
        assertEquals(0, storage.writes)
    }

    @Test
    fun unpairedAndMissingOwnerCannotReadOrWriteAnyProfile() {
        for (owners in listOf(Owners(owner, false), Owners(""))) {
            val storage = Storage(owners)
            val store = PersonalProfileStore(storage, owners)
            assertThrows(PersonalProfileSessionChangedException::class.java) { store.load() }
            assertThrows(PersonalProfileSessionChangedException::class.java) {
                store.replaceConfirmed(PersonalProfileView(owner, 0, null), history(), true)
            }
            assertEquals(0, storage.reads)
            assertEquals(0, storage.writes)
        }
    }

    @Test
    fun changedOwnerCannotApplyTheOldPreviewEvenBeforeFirstSave() {
        val owners = Owners(owner)
        val storage = Storage(owners)
        val store = PersonalProfileStore(storage, owners)
        val view = store.load()
        val reads = storage.reads
        owners.owner = otherOwner
        assertThrows(PersonalProfileOwnerMismatchException::class.java) { store.replaceConfirmed(view, history(), true) }
        assertThrows(PersonalProfileOwnerMismatchException::class.java) { store.clearConfirmed(view, true) }
        assertEquals(reads, storage.reads)
        assertEquals(0, storage.writes)
    }

    @Test
    fun foreignOwnerOnDiskIsNotTreatedAsEmptyOrAutomaticallyTakenOver() {
        val owners = Owners(owner)
        val storage = Storage(owners)
        val store = PersonalProfileStore(storage, owners)
        store.replaceConfirmed(store.load(), history(), true)
        val original = storage.bytes!!.copyOf()
        owners.owner = otherOwner
        val otherStore = PersonalProfileStore(storage, owners)
        assertThrows(PersonalProfileOwnerMismatchException::class.java) { otherStore.load() }
        assertThrows(PersonalProfileOwnerMismatchException::class.java) {
            otherStore.replaceConfirmed(PersonalProfileView(otherOwner, 0, null), history("另一个"), true)
        }
        assertArrayEquals(original, storage.bytes)
        assertEquals(1, storage.writes)
    }

    @Test
    fun stalePreviewCannotOverwriteANewerManualEditOrClearIt() {
        val owners = Owners(owner)
        val storage = Storage(owners)
        val store = PersonalProfileStore(storage, owners)
        val first = store.load()
        val manual = store.replaceConfirmed(first, history("人工修改"), true)
        assertThrows(PersonalProfileGenerationMismatchException::class.java) {
            store.replaceConfirmed(first, history("晚到结果"), true)
        }
        assertThrows(PersonalProfileGenerationMismatchException::class.java) { store.clearConfirmed(first, true) }
        assertEquals(manual, store.load())
        assertEquals(1, storage.writes)
    }

    @Test
    fun sameGenerationWithDifferentDisplayedContentIsRejected() {
        val owners = Owners(owner)
        val storage = Storage(owners)
        val store = PersonalProfileStore(storage, owners)
        val saved = store.replaceConfirmed(store.load(), history(), true)
        val alteredView = saved.copy(history = history("伪造视图"))
        assertThrows(PersonalProfileGenerationMismatchException::class.java) { store.requireCurrent(alteredView) }
        assertThrows(PersonalProfileGenerationMismatchException::class.java) {
            store.replaceConfirmed(alteredView, history("新内容"), true)
        }
        assertEquals(saved, store.load())
        assertEquals(1, storage.writes)
    }

    @Test
    fun malformedUtf8AndJsonNeverBecomeAnEmptyProfileOrExposeTheirText() {
        for (bytes in listOf(byteArrayOf(0xC3.toByte(), 0x28), "{private-synthetic-body".encodeToByteArray())) {
            val owners = Owners(owner)
            val storage = Storage(owners).also { it.bytes = bytes }
            val store = PersonalProfileStore(storage, owners)
            val error = assertThrows(PersonalProfileStateException::class.java) { store.load() }
            assertFalse(error.toString().contains("private-synthetic-body"))
            assertNull(error.cause)
            assertThrows(PersonalProfileStateException::class.java) {
                store.clearConfirmed(PersonalProfileView(owner, 0, null), true)
            }
            assertEquals(0, storage.writes)
            assertArrayEquals(bytes, storage.bytes)
        }
    }

    @Test
    fun unsupportedVersionUnknownFieldsAndInvalidGenerationAreRejected() {
        val owners = Owners(owner)
        val storage = Storage(owners)
        val store = PersonalProfileStore(storage, owners)
        store.clearConfirmed(store.load(), true)
        val original = storage.bytes!!.decodeToString()
        for (invalid in listOf(
            original.replace("\"version\":1", "\"version\":2"),
            original.replace("\"generation\":1", "\"generation\":0"),
            original.replace("\"generation\":1", "\"generation\":9007199254740992"),
            original.replace("\"history\":null", "\"history\":null,\"unexpected\":true"),
        )) {
            storage.bytes = invalid.encodeToByteArray()
            assertThrows(PersonalProfileStateException::class.java) { store.load() }
        }
        assertEquals(1, storage.writes)
    }

    @Test
    fun oversizedFileIsRejectedBeforeParsingWithoutTruncationOrWrites() {
        val owners = Owners(owner)
        val storage = Storage(owners).also { it.bytes = ByteArray(PersonalProfileStore.MAX_STATE_BYTES + 1) }
        assertThrows(PersonalProfileStateException::class.java) { PersonalProfileStore(storage, owners).load() }
        assertEquals(0, storage.writes)
    }

    @Test
    fun readIoFailureDoesNotWriteAndCanBeRetriedWithoutInventingEmptyState() {
        val owners = Owners(owner)
        val storage = Storage(owners)
        val store = PersonalProfileStore(storage, owners)
        val saved = store.replaceConfirmed(store.load(), history(), true)
        storage.failRead = true
        assertThrows(IOException::class.java) { store.load() }
        storage.failRead = false
        assertEquals(saved, store.load())
        assertEquals(1, storage.writes)
    }

    @Test
    fun invalidCandidateIsRejectedBeforeWritingAndDoesNotDisableTheStore() {
        val owners = Owners(owner)
        val storage = Storage(owners)
        val store = PersonalProfileStore(storage, owners)
        val view = store.load()
        val invalid = history().copy(sourceVersions = listOf(PersonalSourceProfileVersion(
            "version-2", "local_temporary", PersonalSourceProfileFields(),
        )))
        assertThrows(IllegalArgumentException::class.java) { store.replaceConfirmed(view, invalid, true) }
        assertEquals(0, storage.writes)
        assertEquals(1L, store.replaceConfirmed(view, history(), true).generation)
    }

    @Test
    fun callerMutableListsAreDetachedFromCommittedHistoryAndFromReloadedViews() {
        val owners = Owners(owner)
        val storage = Storage(owners)
        val store = PersonalProfileStore(storage, owners)
        val names = mutableListOf("A", "B")
        val input = history().copy(versions = listOf(PersonalProfileVersion("global-1", PersonalProfileFields(names = names))))
        val saved = store.replaceConfirmed(store.load(), input, true)
        names.add("C")
        val savedHistory = requireNotNull(saved.history)
        assertEquals(listOf("A", "B"), savedHistory.versions.single().fields.names)
        val exposed = savedHistory.versions.single().fields.names as MutableList<String>
        exposed.add("D")
        assertEquals(listOf("A", "B"), store.load().history!!.versions.single().fields.names)
        assertThrows(PersonalProfileGenerationMismatchException::class.java) { store.requireCurrent(saved) }
        assertEquals(1, storage.writes)
    }

    @Test
    fun failedWriteBeforeCommitRetainsDiskButDisablesInstanceUntilRestart() {
        val owners = Owners(owner)
        val storage = Storage(owners)
        val store = PersonalProfileStore(storage, owners)
        val saved = store.replaceConfirmed(store.load(), history(), true)
        val original = storage.bytes!!.copyOf()
        storage.failBeforeWrite = true
        assertThrows(PersonalProfileStorageUnavailableException::class.java) {
            store.replaceConfirmed(saved, history("新"), true)
        }
        assertArrayEquals(original, storage.bytes)
        storage.failBeforeWrite = false
        assertThrows(PersonalProfileStorageUnavailableException::class.java) { store.load() }
        assertThrows(PersonalProfileStorageUnavailableException::class.java) { store.clearConfirmed(saved, true) }
        assertEquals(saved, PersonalProfileStore(storage, owners).load())
        assertEquals(1, storage.writes)
    }

    @Test
    fun postCommitFailureDoesNotClaimOldStateAndCannotOverwriteWithAnOldView() {
        val owners = Owners(owner)
        val storage = Storage(owners)
        val store = PersonalProfileStore(storage, owners)
        val first = store.load()
        storage.failAfterWrite = true
        assertThrows(PersonalProfileStorageUnavailableException::class.java) { store.replaceConfirmed(first, history(), true) }
        storage.failAfterWrite = false
        assertThrows(PersonalProfileStorageUnavailableException::class.java) { store.load() }
        val reopened = PersonalProfileStore(storage, owners)
        assertEquals(PersonalProfileView(owner, 1, history()), reopened.load())
        assertThrows(PersonalProfileGenerationMismatchException::class.java) { reopened.clearConfirmed(first, true) }
        assertEquals(1, storage.writes)
    }

    @Test
    fun missingCorruptOrUnreadableReadbackDisablesTheWriter() {
        for (mode in 0..2) {
            val owners = Owners(owner)
            val storage = Storage(owners)
            val store = PersonalProfileStore(storage, owners)
            val view = store.load()
            storage.disappearAfterWrite = mode == 0
            storage.alterAfterWrite = mode == 1
            storage.failReadAfterWrite = mode == 2
            assertThrows(PersonalProfileStorageUnavailableException::class.java) { store.replaceConfirmed(view, history(), true) }
            val reads = storage.reads
            assertThrows(PersonalProfileStorageUnavailableException::class.java) { store.load() }
            assertEquals(reads, storage.reads)
            assertEquals(1, storage.writes)
        }
    }

    @Test
    fun confirmedSaveKeepsOverlapsAndIntervalsExactlyWithoutSilentlyRepairingHistory() {
        val owners = Owners(owner)
        val storage = Storage(owners)
        val store = PersonalProfileStore(storage, owners)
        val versions = listOf(
            PersonalProfileVersion("old", PersonalProfileFields(names = listOf("旧")), "2026-01-01T00:00:00Z"),
            PersonalProfileVersion("new", PersonalProfileFields(names = listOf("新")), "2026-12-01T00:00:00Z"),
        )
        val input = history().copy(versions = versions)
        val saved = store.replaceConfirmed(store.load(), input, true)
        assertEquals(input, saved.history)
        assertEquals(PersonalProfileSelection.AmbiguousGlobal(listOf("old", "new")),
            resolvePersonalProfile(saved.history, null, Instant.parse("2026-12-17T12:00:00Z")))
        assertEquals(input, PersonalProfileStore(storage, owners).load().history)
    }

    @Test
    fun lastSafeGenerationIsReadableButCannotWrapOrWriteAgain() {
        val owners = Owners(owner)
        val storage = Storage(owners)
        val store = PersonalProfileStore(storage, owners)
        store.clearConfirmed(store.load(), true)
        storage.bytes = storage.bytes!!.decodeToString().replace("\"generation\":1",
            "\"generation\":" + PersonalProfileStore.MAX_GENERATION).encodeToByteArray()
        val maximum = store.load()
        assertEquals(PersonalProfileStore.MAX_GENERATION, maximum.generation)
        assertThrows(IllegalStateException::class.java) { store.clearConfirmed(maximum, true) }
        assertEquals(maximum, store.load())
        assertEquals(1, storage.writes)
    }
}
