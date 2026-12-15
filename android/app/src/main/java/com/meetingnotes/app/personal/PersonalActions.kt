package com.meetingnotes.app.personal

import android.content.Context
import com.meetingnotes.app.MeetingApp
import com.meetingnotes.app.data.chat.CapturedMessage
import com.meetingnotes.app.data.chat.ChatText
import com.meetingnotes.app.sync.TodoSyncScheduler
import java.time.Instant

object PersonalActions {
    private fun prefs(context: Context) = context.getSharedPreferences("personal_rules", Context.MODE_PRIVATE)
    private fun key(app: String, title: String) = ChatText.hash("$app/$title")
    private fun list(text: String?) = text.orEmpty().split(',', '，', '、').map { ChatText.normalize(it) }
        .filter { it.isNotBlank() }.distinct()

    fun read(context: Context, app: String, title: String): Identity {
        val k = key(app, title)
        val p = prefs(context)
        return Identity(list(p.getString("names$k", "")), list(p.getString("groups$k", "")),
            p.getBoolean("direct$k", false), p.getBoolean("everyone$k", false))
    }

    fun save(context: Context, app: String, title: String, names: String, groups: String, direct: Boolean, everyone: Boolean) {
        val k = key(app, title)
        prefs(context).edit().putString("names$k", names).putString("groups$k", groups)
            .putBoolean("direct$k", direct).putBoolean("everyone$k", everyone && !direct).apply()
    }

    @Synchronized
    fun onCaptured(context: Context, messages: List<CapturedMessage>) {
        val container = (context.applicationContext as MeetingApp).container
        if (container.settings.deviceKind == "capture" || !container.settings.isPaired) return
        val store = container.todoStore
        var dirty = false
        messages.forEach { msg ->
            if (store.items().any { msg.clientMsgId in it.sourceClientMsgIds }) return@forEach
            val profile = read(context, msg.app, msg.title)
            val decision = PersonalRules.evaluate(msg, profile, store.items()) ?: return@forEach
            val d = decision.time
            val old = store.items().find { it.id == decision.changeId }
            if (decision.changeId != null && old == null) return@forEach
            val task = if (old != null) {
                if (old.dueAt == d.at) return@forEach
                store.localSchedule(old.id, d.at, d.date, d.text, d.precision, true, msg.clientMsgId, msg.text, msg.postedAt)
                store.items().firstOrNull { it.reminderKey == old.reminderKey } ?: return@forEach
            } else {
                store.localCreate(title = PersonalRules.taskTitle(msg.text, d), detail = decision.reason, dueAt = d.at,
                    dueDate = d.date, dueText = d.text, duePrecision = d.precision,
                    priority = if (decision.urgent) "high" else "normal", origin = msg,
                    confirmed = decision.confirmed)
            }
            dirty = true
            val fresh = runCatching { Instant.parse(msg.postedAt).isAfter(Instant.now().minusSeconds(3600)) }.getOrDefault(false)
            if (old != null) Reminders.reconcile(context)
            if (fresh && decision.confirmed) {
                Reminders.announce(context, task, if (old != null) "时间已更正 · " + d.text else listOf("新待办", d.text).filter { it.isNotBlank() }.joinToString(" · "), decision.urgent)
            }
        }
        if (dirty) TodoSyncScheduler.enqueue(context)
    }
}
