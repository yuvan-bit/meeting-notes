package com.meetingnotes.app.data

import java.io.IOException
import java.util.TimeZone
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Test

class TodoStorePersistenceTest {
    private class Memory(var raw: String? = null) : TodoPersistence {
        var readsFail = false
        var writesFail = false
        var failAfterPersist = false
        var writes = 0
        override fun read(): String? {
            if (readsFail) throw IOException("unreadable")
            return raw
        }
        override fun write(value: String) {
            writes++
            if (writesFail && !failAfterPersist) throw IOException("unconfirmed")
            raw = value
            if (writesFail) throw IOException("unconfirmed")
        }
    }

    private fun rejected(action: () -> Unit) {
        try { action(); fail("Unavailable persistence must block writes") } catch (_: IOException) { }
    }

    @Test fun missingFileAllowsDurableCreateAndReload() {
        val memory = Memory()
        val store = TodoStore(memory)
        assertNull(store.storageIssue.value)
        val created = store.localCreate("synthetic task")
        assertEquals(1, memory.writes)
        val restored = TodoStore(memory)
        assertEquals(created, restored.items().single())
        assertEquals("create", restored.pendingOps().single().type)
    }

    @Test fun damagedFileCannotBeOverwrittenByCreateSyncOrClear() {
        listOf("{invalid", "{\"version\":2}", "{\"items\":[{\"id\":\"\",\"title\":\"x\"}]}",
            "{\"items\":[{\"id\":\"same\",\"title\":\"x\"},{\"id\":\"same\",\"title\":\"y\"}]}"
        ).forEach { damaged ->
            val memory = Memory(damaged)
            val store = TodoStore(memory)
            assertNotNull(store.storageIssue.value)
            rejected { store.localCreate("must not persist") }
            rejected { store.applySync(TodoPage(items = listOf(TodoItem("remote", title = "remote"))), true) }
            rejected { store.clear() }
            assertFalse(store.expireProminence())
            assertEquals(damaged, memory.raw)
            assertEquals(0, memory.writes)
        }
    }

    @Test fun readFailureIsUnavailableUntilNewInstanceCanReadOriginalState() {
        val original = TodoStoreState(items = listOf(TodoItem("kept", title = "saved")))
        val memory = Memory(Json.encodeToString(original)).apply { readsFail = true }
        val unavailable = TodoStore(memory)
        assertNotNull(unavailable.storageIssue.value)
        memory.readsFail = false
        rejected { unavailable.replaceAll(emptyList()) }
        assertEquals(original.items, TodoStore(memory).items())
        assertEquals(0, memory.writes)
    }

    @Test fun uncertainWriteRetainsLastConfirmedViewAndPreventsFollowingWriter() {
        listOf(false, true).forEach { savedBeforeFailure ->
            val memory = Memory().apply { failAfterPersist = savedBeforeFailure }
            val store = TodoStore(memory)
            val task = store.localCreate("saved")
            val saved = memory.raw
            memory.writesFail = true
            rejected { store.localStatus(task.id, "complete") }
            assertEquals("open", store.items().single().status)
            assertNotNull(store.storageIssue.value)
            memory.writesFail = false
            val unresolvedBytes = memory.raw
            rejected { store.clear() }
            rejected { store.requireHealthy() }
            assertEquals(unresolvedBytes, memory.raw)
            if (!savedBeforeFailure) assertEquals(saved, memory.raw)
            assertEquals(if (savedBeforeFailure) "done" else "open", TodoStore(memory).items().single().status)
            assertEquals(2, memory.writes)
        }
    }

    @Test fun dateSourceZoneAndOutboxSurviveTravelReloadAndReschedule() {
        val before = TimeZone.getDefault()
        try {
            TimeZone.setDefault(TimeZone.getTimeZone("Asia/Shanghai"))
            val memory = Memory()
            val store = TodoStore(memory)
            val created = store.localCreate("date task", dueDate = "2026-12-25", duePrecision = "date")
            assertEquals("Asia/Shanghai", created.dueTimezone)
            assertEquals("Asia/Shanghai", store.pendingOps().single().body!!["due_timezone"]?.toString()?.trim('\"'))
            TimeZone.setDefault(TimeZone.getTimeZone("America/Los_Angeles"))
            val restored = TodoStore(memory)
            assertEquals("Asia/Shanghai", restored.items().single().dueTimezone)
            assertEquals(java.time.Instant.parse("2026-12-25T16:00:00Z"),
                com.meetingnotes.app.personal.TodoDeadline.dateEnd(restored.items().single()))
            restored.localSchedule(created.id, null, "2026-12-26", "new date", "date", dueTimezone = "Asia/Shanghai")
            assertEquals("Asia/Shanghai", TodoStore(memory).items().single().dueTimezone)
            restored.localSchedule(created.id, "2026-12-26T12:00:00Z", null, "precise", "datetime")
            assertNull(TodoStore(memory).items().single().dueTimezone)
        } finally { TimeZone.setDefault(before) }
    }
}
