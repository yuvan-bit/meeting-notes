package com.meetingnotes.app.personal

import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.widget.RemoteViews
import com.meetingnotes.app.MeetingApp
import com.meetingnotes.app.R
import com.meetingnotes.app.data.TodoItem
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

class TodayWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        val container = (context.applicationContext as MeetingApp).container
        refresh(context, if (container.settings.isPaired && container.settings.deviceKind != "capture")
            container.todoStore.items().filter(ReminderPlan::active) else emptyList())
    }

    companion object {
        fun refresh(c: Context, items: List<TodoItem>) {
            val manager = AppWidgetManager.getInstance(c)
            val ids = manager.getAppWidgetIds(ComponentName(c, TodayWidget::class.java))
            if (ids.isEmpty()) return
            val storageIssue = (c.applicationContext as MeetingApp).container.todoStore.storageIssue.value
            val next = if (storageIssue == null) ReminderPlan.next(items) else null
            val views = RemoteViews(c.packageName, R.layout.next_task)
            val whenText = next?.let { ReminderPlan.due(it) }?.let {
                Instant.ofEpochMilli(it).atZone(ZoneId.systemDefault()).format(DateTimeFormatter.ofPattern("M月d日 HH:mm"))
            } ?: next?.dueDate ?: next?.dueText.orEmpty()
            views.setTextViewText(R.id.next_when, if (storageIssue == null)
                listOf("待办 · " + items.size, whenText).joinToString("   ") else "待办 · 存储不可用")
            views.setTextViewText(R.id.next_title, if (storageIssue == null)
                next?.title ?: "眼下没有要办的事" else "请打开应用查看恢复说明")
            views.setOnClickPendingIntent(R.id.next_root, Reminders.open(c, next?.reminderKey.orEmpty()))
            manager.updateAppWidget(ids, views)
        }
    }
}
