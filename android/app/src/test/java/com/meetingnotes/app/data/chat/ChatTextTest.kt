package com.meetingnotes.app.data.chat

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatTextTest {

    @Test
    fun `normalization unifies full width and whitespace`() {
        assertEquals("项目群 通知", ChatText.normalize(" 项目群　 通知 "))
        assertEquals("abc", ChatText.key("ＡＢＣ"))
    }

    @Test
    fun `hash is stable across normalization`() {
        assertEquals(
            ChatText.hash("你明天把表发我"),
            ChatText.hash("  你明天把表发我　"),
        )
    }

    @Test
    fun `hidden detail patterns are detected`() {
        assertTrue(ChatText.isHiddenDetail("你收到一条新消息"))
        assertTrue(ChatText.isHiddenDetail("3 条新消息"))
        assertTrue(ChatText.isHiddenDetail("有新消息"))
        assertFalse(ChatText.isHiddenDetail("你明天把表发我"))
    }

    @Test
    fun `sender prefix is split`() {
        val (sender, body) = ChatText.stripSender("张三：你明天把表发我")
        assertEquals("张三", sender)
        assertEquals("你明天把表发我", body)
        val (none, plain) = ChatText.stripSender("明天见")
        assertEquals(null, none)
        assertEquals("明天见", plain)
    }

    @Test
    fun `api models decode server payload`() {
        val json = Json { ignoreUnknownKeys = true }
        val source = json.decodeFromString<ChatSourceItem>(
            """{"id":"sr_1","provider":"android_notifications","app":"wechat","title":"项目群","aliases":["项目组"],"enabled":true,"updated_at":"2026-11-10T00:00:00Z"}"""
        )
        assertEquals("项目群", source.title)
        assertEquals(listOf("项目组"), source.aliases)
        val todo = json.decodeFromString<com.meetingnotes.app.data.TodoItem>(
            """{"id":"todo_1","title":"发表格","for_me":true,"due_precision":"date","due_inferred":true,"suggested_done":false,"created_at":"2026-11-10T00:00:00Z","updated_at":"2026-11-10T00:00:00Z"}"""
        )
        assertEquals("todo_1", todo.id)
        assertTrue(todo.forMe)
        assertFalse(todo.suggestedDone)
    }
}
