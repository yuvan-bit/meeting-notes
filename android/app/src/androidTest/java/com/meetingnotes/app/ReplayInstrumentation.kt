package com.meetingnotes.app

import android.app.Activity
import android.app.Instrumentation
import android.app.Notification
import android.app.Person
import android.os.Build
import android.os.Bundle
import android.os.Process
import android.service.notification.StatusBarNotification
import com.meetingnotes.app.capture.*
import com.meetingnotes.app.data.*
import com.meetingnotes.app.data.chat.*
import com.meetingnotes.app.personal.*
import java.io.File
import java.time.Instant
import java.time.ZoneId
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/** Run only with -PisolatedReplay=true. No notification access, pairing or network required. */
class ReplayInstrumentation : Instrumentation() {
    override fun onCreate(arguments: Bundle?) { super.onCreate(arguments); start() }

    override fun onStart() {
        // Custom Instrumentation starts before Application.onCreate completes.
        // Drain the main thread before accessing the initialized app container.
        waitForIdleSync()
        val result = runCatching { replay() }
        finish(if (result.isSuccess) Activity.RESULT_OK else Activity.RESULT_CANCELED,
            Bundle().apply { putString("stream", result.exceptionOrNull()?.stackTraceToString() ?: "PASS notification extras, migration, 500 events, replay, offline correction") })
    }

    private fun notificationExtras(source: ChatSourceItem, now: Long) {
        if (Build.VERSION.SDK_INT < 30) return
        val sender = Person.Builder().setName("老师").build()
        val style = Notification.MessagingStyle(Person.Builder().setName("本人").build())
            .setConversationTitle(source.title).setGroupConversation(true)
            .addHistoricMessage(Notification.MessagingStyle.Message("今天15:00前交报告", now - 2, sender))
            .addMessage("更正，16:00前交", now - 1, sender)
        val notification = Notification.Builder(targetContext, "synthetic").setStyle(style).build()
        @Suppress("DEPRECATION")
        val event = StatusBarNotification(NotificationParser.WECHAT_PACKAGE, targetContext.packageName,
            1, null, Process.myUid(), Process.myPid(), 0, notification, Process.myUserHandle(), now)
        val raw = NotificationParserAndroid.fromStatusBar(event)
        val messages = NotificationParser.parse(raw, listOf(source), nowMs = now).messages
        check(messages.size == 2 && messages.all { it.sender == "老师" })
        check("15:00" in messages.first().text && "16:00" in messages.last().text)
        val recent = NotificationParser.parse(raw, listOf(source), nowMs = now, enabledSinceMs = now - 1)
        check(recent.messages == messages.takeLast(1))
    }

    private fun replay() {
        val app = targetContext.applicationContext as MeetingApp
        check(app.packageName == "com.meetingnotes.app.replay")
        // UTP installs the isolated APK with `-r`, so a previous replay run (or a
        // manually launched replay APK) may leave pairing preferences behind.
        // Reset only this sandbox before exercising offline behavior; the main
        // `com.meetingnotes.app` package is a different application/data scope.
        app.container.settings.clearPairing()
        check(!app.container.settings.isPaired)
        val name = "synthetic_queue"
        val now = Instant.now()
        val source = ChatSourceItem(app = "wechat", title = "模拟群")
        notificationExtras(source, now.toEpochMilli())
        val original = CapturedMessage("legacy", "wechat", source.title, sender = "老师", text = "第二组每人今天15:00前交报告",
            postedAt = "2026-12-15T04:10:00Z", capturedAt = now.toString())
        app.deleteDatabase("$name.db")
        val legacy = File(app.filesDir, "$name.json")
        legacy.writeText(Json.encodeToString(CaptureBufferState(items = listOf(original))))
        val queue = CaptureBuffer(app, name)
        check(queue.pending().single() == original && !legacy.exists())
        repeat(500) { n ->
            val raw = RawNotification(NotificationParser.WECHAT_PACKAGE, "key", now.toEpochMilli() + n, 0,
                source.title, "同学：第${n}条", null, emptyList(), null, null, false, emptyList())
            val events = NotificationParser.parse(raw, listOf(source)).messages
            check(queue.accept(events).size == 1 && queue.accept(events).isEmpty())
        }
        check(queue.pending().size == 501)
        val restarted = CaptureBuffer(app, name)
        check(restarted.readyForUpload().single() == original)
        restarted.remove(restarted.pending().map { it.clientMsgId })
        check(restarted.pending().size == 500)
        var calls = 0
        check(!restarted.processLocal { if (++calls == 3) error("synthetic interruption") })
        check(restarted.readyForUpload().size == 2 && calls == 3)
        val retry = CaptureBuffer(app, name)
        check(retry.processLocal { calls++ })
        check(calls == 501 && retry.readyForUpload().size == 500)
        retry.remove(retry.readyForUpload().map { it.clientMsgId })
        val restored = CaptureBuffer(app, name)
        check(restored.pending().isEmpty() && restored.accept(listOf(original)).isEmpty())
        check(restored.clear())
        check(restored.accept(listOf(original)).size == 1 && restored.pending().single() == original)
        check(restored.clear() && restored.pending().isEmpty())
        val store = app.container.todoStore
        store.clear()
        val zone = ZoneId.of("Asia/Shanghai")
        val profile = Identity(groups = listOf("第二组"))
        val first = checkNotNull(PersonalRules.evaluate(original, profile, emptyList(), zone))
        check(first.confirmed)
        val item = store.localCreate(PersonalRules.taskTitle(original.text, first.time), dueAt = first.time.at, origin = original)
        val change = original.copy(clientMsgId = "correction", postedAt = "2026-12-15T04:12:00Z", text = "更正，16:00 前交")
        val revised = checkNotNull(PersonalRules.evaluate(change, profile, store.items(), zone))
        check(revised.changeId == item.id)
        store.localSchedule(item.id, revised.time.at, null, revised.time.text, "datetime", true, change.clientMsgId, change.text)
        val reloaded = TodoStore(app)
        check(reloaded.items().single().dueAt == "2026-12-15T08:00:00Z" && reloaded.pendingOps().size == 2)
        store.clear()
    }
}
