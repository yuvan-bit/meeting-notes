package com.meetingnotes.app.capture

import com.meetingnotes.app.data.chat.ChatSourceItem
import com.meetingnotes.app.data.chat.NotificationWindow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
    fun attachedContextIsTimeBoundAndRetainsOriginalId() {
        val first = RawMessage("老师", "第二组交报告", 900)
        val correction = RawMessage("老师", "更正，16:00前交", 980)
        val batch = raw(messages = listOf(correction)).copy(history = listOf(
            first, correction, first.copy(timestampMs = 600), first.copy(timestampMs = null),
            first.copy(sender = null), first.copy(timestampMs = 1200), first.copy(timestampMs = 990),
            first.copy(text = "3条新消息")
        ))
        val result = NotificationParser.parse(batch, sources, nowMs = 1050, enabledSinceMs = 800).messages
        assertEquals(listOf(first.text, "更正,16:00前交"), result.map { it.text })
        val earlier = NotificationParser.parse(raw(messages = listOf(first)), sources).messages.single()
        assertEquals(earlier.clientMsgId, result.first().clientMsgId)
        assertEquals(1, NotificationParser.parse(batch.copy(isGroupSummary = true), sources).messages.size)
        assertTrue(NotificationParser.parse(batch, emptyList()).messages.isEmpty())
    }

    @Test
    fun hiddenOrMissingPreviewNeverFallsBackToHistoricalText() {
        val history = listOf(RawMessage("甲", "旧的内容", 800))
        val invisible = raw(messages = listOf(RawMessage("乙", "3条新消息", 900))).copy(history = history)
        assertTrue(NotificationParser.parse(invisible, sources).messages.isEmpty())
        assertTrue(NotificationParser.parse(raw(text = null).copy(history = history), sources).messages.isEmpty())
    }

    @Test
    fun bigPictureRequiresAnUnambiguousOriginalSingleMessage() {
        val single = raw(messages = listOf(RawMessage("老师", "[图片]", 900)))
        val accepted = NotificationParser.parse(single, sources, nowMs = 1050, enabledSinceMs = 800).messages
        assertTrue(NotificationParser.canUseBigPicture(single, accepted))
        val olderSibling = single.copy(messages = listOf(RawMessage("老师", "[图片]", 700)) + single.messages)
        val afterFilter = NotificationParser.parse(olderSibling, sources, nowMs = 1050, enabledSinceMs = 800).messages
        assertEquals(1, afterFilter.size)
        assertFalse(NotificationParser.canUseBigPicture(olderSibling, afterFilter))
        val hiddenSibling = single.copy(messages = single.messages + RawMessage("老师", "你收到一条新消息", 950))
        val visibleOnly = NotificationParser.parse(hiddenSibling, sources, nowMs = 1050).messages
        assertEquals(1, visibleOnly.size)
        assertFalse(NotificationParser.canUseBigPicture(hiddenSibling, visibleOnly))
        val plain = raw(text = "[图片]")
        assertTrue(NotificationParser.canUseBigPicture(plain, NotificationParser.parse(plain, sources).messages))
        val lines = raw(textLines = listOf("老师：[图片]", "你收到一条新消息"))
        assertFalse(NotificationParser.canUseBigPicture(lines, NotificationParser.parse(lines, sources).messages))
        val counted = plain.copy(title = "[3条新消息] 项目群")
        assertFalse(NotificationParser.canUseBigPicture(counted, NotificationParser.parse(counted, sources).messages))
        assertFalse(NotificationParser.canUseBigPicture(single.copy(isGroupSummary = true), accepted))
    }

    @Test
    fun `same message replay is stable while sender deadline and timestamp changes survive`() {
        val batch = raw(messages = listOf(
            RawMessage("甲", "15:00 前交报告", now),
            RawMessage("乙", "15:00 前交报告", now),
            RawMessage("甲", "16:00 前交报告", now),
            RawMessage("甲", "15:00 前交报告", now + 1),
        ))
        val first = NotificationParser.parse(batch, sources, nowMs = now).messages
        val replay = NotificationParser.parse(batch.copy(postTime = now + 100), sources, nowMs = now + 100).messages
        assertEquals(4, first.map { it.clientMsgId }.distinct().size)
        assertEquals(first.map { it.clientMsgId }, replay.map { it.clientMsgId })
    }

    @Test
    fun `reconnection rejects pre-opt-in posts and historic items`() {
        val batch = raw(messages = listOf(RawMessage("甲", "历史消息", 700), RawMessage("乙", "新消息", 950)))
        assertTrue(NotificationParser.parse(batch, sources, enabledSinceMs = 1200).messages.isEmpty())
        val visible = NotificationParser.parse(batch, sources, enabledSinceMs = 850).messages
        assertEquals("新消息", visible.single().text)
    }

    @Test
    fun `summary lines retain distinct senders and protect time links and corrections`() {
        val lines = listOf("甲：收到", "乙：收到", "15:30 前提交", "明天 10:00 到场", "https://example.org", "更正：改到下午")
        val items = NotificationParser.parse(raw(groupSummary = true, textLines = lines), sources).messages
        assertEquals(listOf("甲", "乙", null, null, null, null), items.map { it.sender })
        assertEquals("15:30 前提交", items[2].text)
        assertEquals("更正:改到下午", items.last().text)
    }

    @Test
    fun `empty structured message falls back to big text`() {
        val input = raw(messages = listOf(RawMessage(null, "", now)), bigText = "甲: 请回复\n乙: 我来做")
        assertEquals(listOf("请回复", "我来做"), NotificationParser.parse(input, sources).messages.map { it.text })
    }

    @Test
    fun `rolling window skips only ordered history in multi line updates`() {
        val previous = listOf("A", "B", "C")
        assertEquals(2, NotificationWindow.overlap(previous, listOf("B", "C", "D")))
        assertEquals(3, NotificationWindow.overlap(previous, previous + "D"))
        assertEquals(0, NotificationWindow.overlap(previous, listOf("C")))
        assertEquals(0, NotificationWindow.overlap(previous, listOf("B", "D")))
    }

    @Test
    fun `500 independent updates keep their identity when replayed`() {
        val messages = (0 until 500).map { i ->
            val input = raw(text = "张三：请提交报告").copy(postTime = now + i * 1000)
            NotificationParser.parse(input, sources, nowMs = now).messages.single().clientMsgId
        }
        assertEquals(500, messages.distinct().size)
    }

    @Test
    fun `count decorations do not widen ambiguous or disabled sources`() {
        val decorated = raw(title = "[3条新消息] 项目群")
        assertEquals("项目群", NotificationParser.parse(decorated, sources).messages.single().title)
        val disabled = ChatSourceItem(app = "wechat", title = decorated.title!!, enabled = false)
        assertTrue(NotificationParser.parse(decorated, sources + disabled).messages.isEmpty())
        val conflict = ChatSourceItem(app = "wechat", title = "其他群", aliases = listOf("项目群"))
        assertTrue(NotificationParser.parse(decorated, sources + conflict).messages.isEmpty())
        assertTrue(NotificationParser.parse(raw(title = "其他项目群"), sources).messages.isEmpty())
    }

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
        assertEquals("sr_3", result.messages.single().stableSourceId)
    }

    @Test fun localWhitelistEntryDoesNotImplyStableServerSourceId() {
        val local = ChatSourceItem(id = "local_temporary", app = "wechat", title = "项目群")
        val result = NotificationParser.parse(raw(), listOf(local), nowMs = now).messages.single()
        assertNull(result.stableSourceId)
    }

    @Test fun staleSourceDirectoryCanCaptureButCannotGrantServerSourceIdentity() {
        val result = NotificationParser.parse(
            raw(), sources, nowMs = now, allowStableSourceIds = false,
        ).messages.single()
        assertNull(result.stableSourceId)
        assertEquals("项目群", result.title)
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

    @Test fun manualSharesAreNotOptIns() {
        val source = sources.first().copy(provider = "manual")
        assertTrue(NotificationParser.parse(raw(), listOf(source)).messages.isEmpty())
    }

    @Test fun mixedDetailsCountOnlyVisibleMessages() {
        val result = NotificationParser.parse(raw(textLines = listOf("甲：请确认", "你收到一条新消息")), sources)
        assertTrue(result.hiddenDetail)
        assertEquals("请确认", result.messages.single().text)
    }
}
