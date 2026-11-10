package com.meetingnotes.app.capture

import com.meetingnotes.app.data.chat.ChatSourceItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NotificationParserTest {

    private val now = 1_700_000_000_000L

    private val sources = listOf(
        ChatSourceItem(id = "sr_1", app = "wechat", title = "项目群"),
        ChatSourceItem(id = "sr_2", app = "wecom", title = "企业项目组"),
        ChatSourceItem(
            id = "sr_3",
            app = "wechat",
            title = "家庭群",
            aliases = listOf("一家人"),
        ),
    )

    private fun raw(
        packageName: String = NotificationParser.WECHAT_PACKAGE,
        title: String? = "项目群",
        text: String? = "你明天下午3点前把表发我",
        bigText: String? = null,
        textLines: List<String> = emptyList(),
        conversationTitle: String? = null,
        groupSummary: Boolean = false,
        messages: List<RawMessage> = emptyList(),
    ) = RawNotification(
        packageName = packageName,
        key = "key",
        postTime = 1_000,
        whenTime = 2_000,
        title = title,
        text = text,
        bigText = bigText,
        textLines = textLines,
        conversationTitle = conversationTitle,
        subText = null,
        isGroupSummary = groupSummary,
        messages = messages,
    )

    @Test
    fun `private wechat notification is captured`() {
        val result = NotificationParser.parse(raw(), sources, nowMs = now)
        assertEquals(1, result.messages.size)
        val message = result.messages.single()
        assertEquals("项目群", message.title)
        assertEquals("你明天下午3点前把表发我", message.text)
        assertEquals("notification", message.captureMethod)
        assertEquals("low", message.fidelity)
        assertNull(message.sender)
    }

    @Test
    fun `messaging style keeps sender and high fidelity`() {
        val result = NotificationParser.parse(
            raw(
                conversationTitle = "项目群",
                text = "张三: 你明天下午3点前把表发我",
                messages = listOf(
                    RawMessage("张三", "你明天下午3点前把表发我", 1_700_000_000_000)
                ),
            ),
            sources,
            nowMs = now,
        )
        val message = result.messages.single()
        assertEquals("张三", message.sender)
        assertEquals("high", message.fidelity)
        assertEquals("notification", message.postedAtSource)
    }

    @Test
    fun `text lines split sender and deduplicate`() {
        val result = NotificationParser.parse(
            raw(
                conversationTitle = "项目群",
                text = null,
                textLines = listOf(
                    "张三：你明天下午3点前把表发我",
                    "李四：收到",
                    "李四：收到",
                ),
            ),
            sources,
            nowMs = now,
        )
        assertEquals(2, result.messages.size)
        assertEquals("张三", result.messages[0].sender)
        assertEquals("你明天下午3点前把表发我", result.messages[0].text)
        assertEquals("李四", result.messages[1].sender)
    }

    @Test
    fun `hidden detail is not captured`() {
        val result = NotificationParser.parse(
            raw(text = "你收到一条新消息"),
            sources,
            nowMs = now,
        )
        assertTrue(result.messages.isEmpty())
        assertTrue(result.hiddenDetail)
    }

    @Test
    fun `non whitelisted source is ignored`() {
        val result = NotificationParser.parse(
            raw(title = "另一个群"),
            sources,
            nowMs = now,
        )
        assertTrue(result.messages.isEmpty())
        assertEquals("source_not_whitelisted", result.ignored)
    }

    @Test
    fun `other package is ignored`() {
        val result = NotificationParser.parse(
            raw(packageName = "com.example.other"),
            sources,
            nowMs = now,
        )
        assertTrue(result.messages.isEmpty())
        assertEquals("package_ignored", result.ignored)
    }

    @Test
    fun `group summary is ignored`() {
        val result = NotificationParser.parse(
            raw(text = "3 条新消息", groupSummary = true),
            sources,
            nowMs = now,
        )
        assertTrue(result.messages.isEmpty())
        assertEquals("group_summary", result.ignored)
    }

    @Test
    fun `alias matches source and uses canonical title`() {
        val result = NotificationParser.parse(
            raw(title = "一家人", text = "明天记得买菜"),
            sources,
            nowMs = now,
        )
        assertEquals("家庭群", result.messages.single().title)
    }

    @Test
    fun `long text is truncated and marked`() {
        val result = NotificationParser.parse(
            raw(text = "长".repeat(5000)),
            sources,
            nowMs = now,
        )
        val message = result.messages.single()
        assertEquals(4000, message.text.length)
        assertTrue(message.possiblyTruncated)
        assertEquals("low", message.fidelity)
    }

    @Test
    fun `wecom package maps to wecom source`() {
        val result = NotificationParser.parse(
            raw(
                packageName = NotificationParser.WECOM_PACKAGE,
                title = "企业项目组",
                text = "明天十点开会",
            ),
            sources,
            nowMs = now,
        )
        assertEquals("wecom", result.messages.single().app)
    }
}
