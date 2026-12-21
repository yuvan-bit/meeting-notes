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
        synchronized(container.settings) {
            if (container.settings.deviceKind == "capture" || !container.settings.isPaired) return
            // Pairing, profile edits and todo writes share this owner lock.
            // A failed authority read must never revive an old per-title identity.
            val profileView = runCatching { container.personalProfiles.load() }.getOrNull() ?: return
            val store = container.todoStore
            // Propagate unavailability so the durable capture queue does not mark it checked.
            store.requireHealthy()
            var dirty = false
            messages.forEach { msg ->
                if (store.items().any { msg.clientMsgId in it.sourceClientMsgIds }) return@forEach
                val occurredAt = if (msg.postedAtSource != "approx")
                    runCatching { Instant.parse(msg.postedAt) }.getOrNull() else null
                val nickname = runCatching { container.accountIdentity.nicknameAt(occurredAt) }.getOrNull()
                val baseProfile = when (val resolved = globalProfileIdentityForMessage(profileView, msg)) {
                    PersonalProfileResponsibilityIdentity.LegacyNotCreated -> read(context, msg.app, msg.title)
                    is PersonalProfileResponsibilityIdentity.Resolved -> resolved.identity
                    is PersonalProfileResponsibilityIdentity.Undetermined -> {
                        // Explicit @all in an opted-in source is independent of personal names.
                        // A cleared/unknown profile must still never revive legacy names.
                        if (Regex("@(?:所有人|全体成员)(?=$|[ ，,。:：、;；!！请记得])").containsMatchIn(msg.text)) Identity()
                        else if (resolved.reason == PersonalProfileUndeterminedReason.UNKNOWN_MESSAGE_TIME &&
                            msg.captureMethod == "manual") {
                            Identity(names = profileView.history?.versions.orEmpty().flatMap { it.fields.names }
                                .filter { it.isNotBlank() }.distinct(), uncertainIdentity = true)
                        } else if (nickname != null && resolved.reason in setOf(
                            PersonalProfileUndeterminedReason.CLEARED, PersonalProfileUndeterminedReason.MISSING_GLOBAL_PROFILE,
                        )) Identity() else return@forEach
                    }
                }
                val authorized = msg.captureMethod == "manual" || container.chatSources.snapshot().count {
                    it.enabled && it.app == msg.app && ChatText.key(it.title) == ChatText.key(msg.title)
                } == 1
                val profile = baseProfile.copy(names = (baseProfile.names + listOfNotNull(nickname)).filter {
                    it.isNotBlank()
                }.distinct(), authorizedSource = authorized)
                val decision = PersonalRules.evaluate(msg, profile, store.items()) ?: return@forEach
                val d = decision.time
                val old = store.items().find { it.id == decision.changeId }
                if (decision.changeId != null && old == null) return@forEach
                val task = if (old != null) {
                    if (old.dueAt == d.at && old.dueDate == d.date) return@forEach
                    store.localSchedule(old.id, d.at, d.date, d.text, d.precision, true, msg.clientMsgId, msg.text, msg.postedAt)
                    store.items().firstOrNull { it.reminderKey == old.reminderKey } ?: return@forEach
                } else {
                    store.localCreate(title = PersonalRules.taskTitle(msg.text, d), detail = decision.reason, dueAt = d.at,
                        dueDate = d.date, dueText = d.text, duePrecision = d.precision,
                        priority = if (decision.urgent) "high" else "normal", origin = msg,
                        confirmed = decision.confirmed, ownershipEvidence = decision.reason)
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
}
