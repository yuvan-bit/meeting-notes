package com.meetingnotes.app.sync

import com.meetingnotes.app.data.TodoItem
import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.Duration
import java.time.Instant

class TodoPushSelectorTest {

    private val now = Instant.parse("2026-11-10T03:00:00Z")

    private fun todo(
        id: String,
        sourceId: String? = "sr_1",
        status: String = "open",
        forMe: Boolean = true,
        createdAt: Instant = now.minus(Duration.ofMinutes(5)),
        deletedAt: String? = null,
    ) = TodoItem(
        id = id,
        sourceId = sourceId,
        title = "待办$id",
        status = status,
        forMe = forMe,
        createdAt = createdAt.toString(),
        updatedAt = createdAt.toString(),
        deletedAt = deletedAt,
    )

    @Test
    fun `new chat todo is selected`() {
        val items = TodoPushSelector.newChatTodos(setOf("old"), listOf(todo("new")), now)
        assertEquals(listOf("new"), items.map { it.id })
    }

    @Test
    fun `suggestions and phone acknowledgements stay silent`() {
        val items = TodoPushSelector.newChatTodos(
            emptySet(),
            listOf(todo("suggested", status = "suggested"), todo("remote").copy(reminderKey = "local_a")),
            now,
        )
        assertEquals(emptyList<String>(), items.map { it.id })
    }

    @Test
    fun `manual and other-person todos are not pushed`() {
        val items = TodoPushSelector.newChatTodos(
            emptySet(),
            listOf(
                todo("manual", sourceId = null),
                todo("other", forMe = false),
            ),
            now,
        )
        assertEquals(emptyList<String>(), items.map { it.id })
    }

    @Test
    fun `existing deleted old and closed todos are not pushed`() {
        val items = TodoPushSelector.newChatTodos(
            setOf("existing"),
            listOf(
                todo("existing"),
                todo("deleted", deletedAt = now.toString()),
                todo("old", createdAt = now.minus(Duration.ofHours(2))),
                todo("done", status = "done"),
            ),
            now,
        )
        assertEquals(emptyList<String>(), items.map { it.id })
    }
}
