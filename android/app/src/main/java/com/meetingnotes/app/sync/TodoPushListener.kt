package com.meetingnotes.app.sync

import android.content.Context
import com.meetingnotes.app.MeetingApp
import com.meetingnotes.app.Notifications
import com.meetingnotes.app.data.TodoItem
import com.meetingnotes.app.data.TodoSync
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.time.Duration
import java.time.Instant

object TodoPushSelector {
    fun newChatTodos(
        before: Set<String>,
        items: List<TodoItem>,
        now: Instant = Instant.now(),
    ): List<TodoItem> {
        val cutoff = now.minus(Duration.ofHours(1))
        return items
            .filter { todo ->
                todo.deletedAt == null &&
                    todo.id !in before &&
                    todo.sourceId != null &&
                    todo.forMe &&
                    (todo.status == "open" || todo.status == "suggested") &&
                    runCatching {
                        Instant.parse(todo.createdAt).isAfter(cutoff)
                    }.getOrDefault(true)
            }
            .sortedBy { it.createdAt }
    }
}

/**
 * 独立的 todos 通道长轮询：电脑处理完聊天并回传后，服务器 bump todos，
 * 这里收到变化即同步并发出独立通知；不依赖会议 notes 通道。
 */
object TodoPushListener {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var job: Job? = null

    fun start(context: Context) {
        val app = context.applicationContext as? MeetingApp ?: return
        if (job?.isActive == true) return
        job = scope.launch { loop(app) }
    }

    private suspend fun loop(app: MeetingApp) {
        val container = app.container
        while (currentCoroutineContext().isActive) {
            if (!container.settings.isPaired || container.settings.deviceKind == "capture") {
                delay(5_000)
                continue
            }
            try {
                var since = container.api.todoNotifications(0, 0).version
                while (currentCoroutineContext().isActive && container.settings.isPaired) {
                    val response = container.api.todoNotifications(since, 25)
                    since = response.version
                    if (!response.changed) continue
                    val before = container.todoStore.items().map { it.id }.toSet()
                    var sync = TodoSync.sync(container.api, container.todoStore)
                    if (!sync.ok) {
                        delay(5_000)
                        sync = TodoSync.sync(container.api, container.todoStore)
                    }
                    if (!sync.ok) continue
                    val newItems = TodoPushSelector.newChatTodos(
                        before,
                        container.todoStore.items(),
                    )
                    if (newItems.isNotEmpty()) {
                        val title = if (newItems.size == 1) {
                            "新待办：${newItems.first().title}"
                        } else {
                            "新增 ${newItems.size} 条待办"
                        }
                        val text = newItems.take(3).joinToString("；") { todo ->
                            if (todo.dueText.isBlank()) {
                                todo.title
                            } else {
                                "${todo.title}（${todo.dueText}）"
                            }
                        }.take(300)
                        Notifications.todoPush(app, title, text)
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                delay(15_000)
            }
        }
    }
}
