package com.meetingnotes.app.personal

import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.core.app.NotificationCompat
import com.meetingnotes.app.MainActivity
import com.meetingnotes.app.MeetingApp
import com.meetingnotes.app.Notifications
import com.meetingnotes.app.R
import com.meetingnotes.app.data.TodoItem
import com.meetingnotes.app.sync.TodoSyncScheduler
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.combine
import java.io.IOException
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

object ReminderPlan {
    fun active(item: TodoItem) = item.status == "open" && item.forMe && item.deletedAt == null
    fun due(item: TodoItem) = runCatching { Instant.parse(item.dueAt).toEpochMilli() }.getOrNull()
    fun next(items: List<TodoItem>): TodoItem? = items.filter { active(it) &&
        (it.prominenceStartedAt == null || ProminencePlan.active(it)) }.minWithOrNull(
        compareBy<TodoItem> { item ->
            due(item) ?: TodoDeadline.dateEnd(item)?.toEpochMilli() ?: Long.MAX_VALUE
        }.thenBy { it.priority != "high" }.thenBy { it.createdAt }
    )

    fun trigger(item: TodoItem, now: Long, snooze: Long = 0): Long? {
        if (!active(item)) return null
        val deadline = due(item)
        if (snooze > 0) return if (deadline == null || deadline <= snooze - 600_000) snooze else minOf(deadline, snooze)
        if (deadline == null || deadline < now - 3_600_000L) return null
        return deadline - 15 * 60_000L
    }
}

object Reminders {
    const val ALERT = "personal_due"
    const val OPEN = "com.meetingnotes.app.OPEN_TODOS"
    const val PROMINENT = "recording_task_focus"
    private const val REQUEST = 1220
    private const val FLAGS = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private fun prefs(c: Context) = c.getSharedPreferences("local_reminders", Context.MODE_PRIVATE)
    private fun alarms(c: Context) = c.getSystemService(AlarmManager::class.java)
    private fun manager(c: Context) = c.getSystemService(NotificationManager::class.java)
    fun exact(c: Context) = Build.VERSION.SDK_INT < 31 || alarms(c).canScheduleExactAlarms()
    fun enabled(c: Context) = manager(c).areNotificationsEnabled() && manager(c).getNotificationChannel(ALERT)?.importance != NotificationManager.IMPORTANCE_NONE

    fun start(app: MeetingApp) {
        manager(app).createNotificationChannel(NotificationChannel(ALERT, "临近截止与紧急变更", NotificationManager.IMPORTANCE_HIGH))
        manager(app).createNotificationChannel(NotificationChannel(PROMINENT, "录音任务持续醒目", NotificationManager.IMPORTANCE_LOW))
        scope.launch {
            val store = app.container.todoStore
            combine(store.state, store.storageIssue) { _, _ -> Unit }.collect { reconcile(app) }
        }
    }

    fun open(c: Context, key: String = ""): PendingIntent {
        val i = Intent(c, MainActivity::class.java).setAction(OPEN)
            .setData(Uri.Builder().scheme("meeting").authority("task").appendPath(key).build())
            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        return PendingIntent.getActivity(c, REQUEST, i, FLAGS)
    }

    private fun event(c: Context, key: String, action: String): PendingIntent {
        val i = Intent(c, ReminderReceiver::class.java).setAction(action)
            .setData(Uri.Builder().scheme("meeting").authority("task").appendPath(key).build())
        return PendingIntent.getBroadcast(c, REQUEST, i, FLAGS)
    }

    @Synchronized
    fun announce(c: Context, item: TodoItem, label: String, urgent: Boolean) {
        val store = (c.applicationContext as MeetingApp).container.todoStore
        if (store.storageIssue.value != null) return
        val live = store.items()
            .find { it.reminderKey == item.reminderKey } ?: return
        if (!ReminderPlan.active(live) || live.dueAt != item.dueAt) return
        val now = System.currentTimeMillis()
        if ((ReminderPlan.trigger(live, now) ?: Long.MAX_VALUE) <= now ||
            prefs(c).getLong("later" + live.reminderKey, 0) > now) return
        show(c, live, label, urgent)
    }

    private fun show(c: Context, item: TodoItem, label: String, urgent: Boolean): Boolean {
        if (!ReminderPlan.active(item) || !manager(c).areNotificationsEnabled()) return false
        val key = item.reminderKey
        val builder = NotificationCompat.Builder(c, if (urgent) ALERT else Notifications.CHANNEL_TODO_PUSH)
            .setSmallIcon(R.drawable.ic_mic).setContentTitle(label).setContentText(item.title)
            .setStyle(NotificationCompat.BigTextStyle().bigText(item.title))
            .setVisibility(NotificationCompat.VISIBILITY_SECRET).setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setContentIntent(open(c, key)).setAutoCancel(true)
            .setSilent(!urgent)
            .addAction(0, "已完成", event(c, key, "done"))
        if (canSnooze(item)) builder.addAction(0, "稍后 10 分钟", event(c, key, "later"))
        return runCatching { manager(c).notify(key, REQUEST, builder.build()) }.isSuccess
    }

    private fun showProminence(c: Context, item: TodoItem): Boolean {
        if (!manager(c).areNotificationsEnabled()) return false
        val builder = NotificationCompat.Builder(c, PROMINENT)
            .setSmallIcon(R.drawable.ic_mic).setContentTitle("录音中的待办 · 持续醒目").setContentText(item.title)
            .setStyle(NotificationCompat.BigTextStyle().bigText(item.title))
            .setVisibility(NotificationCompat.VISIBILITY_SECRET).setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setContentIntent(open(c, item.reminderKey)).setAutoCancel(false).setOnlyAlertOnce(true).setSilent(true)
            .setDeleteIntent(event(c, item.reminderKey, "cancel_prominence"))
            .addAction(0, "取消醒目", event(c, item.reminderKey, "cancel_prominence"))
            .addAction(0, "已完成", event(c, item.reminderKey, "done"))
        return runCatching { manager(c).notify(item.reminderKey, REQUEST, builder.build()) }.isSuccess
    }

    fun canSnooze(item: TodoItem): Boolean {
        val left = (ReminderPlan.due(item) ?: return true) - System.currentTimeMillis()
        return left > 600_000 || left <= 0
    }

    @Synchronized
    fun later(c: Context, item: TodoItem) {
        if (!canSnooze(item)) return
        val k = item.reminderKey
        prefs(c).edit().putLong("later$k", System.currentTimeMillis() + 600_000).remove("fired$k").apply()
        manager(c).cancel(k, REQUEST)
        reconcile(c)
    }

    private fun schedule(c: Context, key: String, at: Long): Boolean {
        val pending = event(c, key, "due")
        if (exact(c) && runCatching {
                alarms(c).setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pending)
            }.isSuccess) return true
        return runCatching { alarms(c).setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pending) }.isSuccess
    }

    @Synchronized
    fun reconcile(c: Context, force: Boolean = false) {
        val container = (c.applicationContext as MeetingApp).container
        try {
            if (container.todoStore.expireProminence()) TodoSyncScheduler.enqueue(c)
        } catch (failure: IOException) {
            if (container.todoStore.storageIssue.value == null) throw failure
        }
        val items = if (container.todoStore.storageIssue.value == null &&
            container.settings.isPaired && container.settings.deviceKind != "capture")
            container.todoStore.items().filter(ReminderPlan::active) else emptyList()
        val p = prefs(c)
        val current = items.map { it.reminderKey }.toSet()
        val oldKeys = p.getStringSet("keys", emptySet()).orEmpty()
        val editor = p.edit()
        for (key in oldKeys - current) {
            alarms(c).cancel(event(c, key, "due"))
            alarms(c).cancel(event(c, key, "prominence_end"))
            manager(c).cancel(key, REQUEST)
            editor.remove("later$key").remove("fired$key").remove("due$key")
        }
        val now = System.currentTimeMillis()
        for (item in items) {
            val k = item.reminderKey
            if (item.prominenceStartedAt != null) {
                alarms(c).cancel(event(c, k, "due"))
                if (ProminencePlan.active(item, Instant.ofEpochMilli(now))) {
                    showProminence(c, item)
                    val end = ProminencePlan.end(item)?.toEpochMilli()
                    if (end != null) {
                        val pending = event(c, k, "prominence_end")
                        if (!(exact(c) && runCatching {
                            alarms(c).setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, end, pending)
                        }.isSuccess)) runCatching {
                            alarms(c).setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, end, pending)
                        }
                    }
                } else {
                    manager(c).cancel(k, REQUEST)
                    alarms(c).cancel(event(c, k, "prominence_end"))
                }
                continue
            }
            val due = ReminderPlan.due(item)?.toString() ?: item.dueDate.orEmpty()
            val changed = p.contains("due$k") && p.getString("due$k", "") != due
            if (changed) {
                editor.remove("later$k").remove("fired$k")
                alarms(c).cancel(event(c, k, "due"))
                manager(c).cancel(k, REQUEST)
            }
            editor.putString("due$k", due)
            val delay = if (changed) 0L else p.getLong("later$k", 0)
            val at = ReminderPlan.trigger(item, now, delay) ?: continue
            if (!changed && p.getLong("fired$k", 0) == at) continue
            if (at <= now) {
                if (!enabled(c)) continue
                val whenText = ReminderPlan.due(item)?.let { Instant.ofEpochMilli(it).atZone(ZoneId.systemDefault())
                    .format(DateTimeFormatter.ofPattern("HH:mm")) }
                val label = when {
                    delay > 0 -> "稍后提醒"
                    (ReminderPlan.due(item) ?: now) <= now -> "已到时间 · $whenText"
                    else -> "即将到期 · $whenText"
                }
                if (show(c, item, label, true)) {
                    editor.putLong("fired$k", at)
                    if (delay > 0) {
                        editor.remove("later$k")
                        val normal = ReminderPlan.trigger(item, now)
                        if (normal != null && normal > now) {
                            if (!schedule(c, k, normal)) editor.remove("due$k")
                        } else if (normal != null) editor.putLong("fired$k", normal)
                    }
                }
            } else if (force || changed || delay > 0 || k !in oldKeys || !p.contains("due$k")) {
                if (!schedule(c, k, at)) editor.remove("due$k")
            }
        }
        editor.putStringSet("keys", current).apply()
        TodayWidget.refresh(c, items)
    }
}

class ReminderReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            val store = (context.applicationContext as MeetingApp).container.todoStore
            try {
                if (store.storageIssue.value != null) {
                    Reminders.reconcile(context)
                    return@launch
                }
                val item = store.items().find { it.reminderKey == intent.data?.lastPathSegment && ReminderPlan.active(it) }
                when (intent.action) {
                    "done" -> if (item != null) {
                        store.localStatus(item.id, "complete")
                        TodoSyncScheduler.enqueue(context)
                        Reminders.reconcile(context)
                    }
                    "later" -> if (item != null) Reminders.later(context, item)
                    "cancel_prominence" -> if (item != null) {
                        store.cancelProminence(item.id)
                        TodoSyncScheduler.enqueue(context)
                        Reminders.reconcile(context)
                    }
                    else -> Reminders.reconcile(context, true)
                }
            } catch (failure: IOException) {
                if (store.storageIssue.value == null) throw failure
                Reminders.reconcile(context)
            } finally { pending.finish() }
        }
    }
}
