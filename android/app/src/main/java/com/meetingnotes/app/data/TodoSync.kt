package com.meetingnotes.app.data

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonObject

data class TodoSyncResult(
    val ok: Boolean,
    val message: String? = null,
)

object TodoSync {

    private val mutex = Mutex()

    suspend fun sync(api: ApiClient, store: TodoStore): TodoSyncResult = mutex.withLock {
        try {
            store.requireHealthy()
            val snapshot = pull(api, store)
            store.applySync(snapshot, full = store.lastSyncAt() == null)
            push(api, store, snapshot.supportsPhoneActions)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            return@withLock TodoSyncResult(false, e.message ?: "同步待办失败")
        }
    }

    private suspend fun pull(api: ApiClient, store: TodoStore): TodoPage {
        val since = store.lastSyncAt()
        var cursor: String? = null
        // Apply the whole snapshot only once. A failed page must not advance lastSyncAt.
        val items = mutableListOf<TodoItem>()
        val deleted = mutableSetOf<String>()
        var watermark: String? = null
        var supported = true
        do {
            val page = api.listTodos(scope = "all", since = since, limit = 200, cursor = cursor)
            supported = supported && page.supportsPhoneActions
            if (watermark == null) watermark = page.serverTime
            items.addAll(page.items)
            deleted.addAll(page.deletedIds)
            cursor = page.nextCursor
        } while (cursor != null)
        return TodoPage(supportsPhoneActions = supported, items = items.filterNot { it.id in deleted },
            deletedIds = deleted.toList(), serverTime = watermark.orEmpty())
    }

    private suspend fun push(api: ApiClient, store: TodoStore, supported: Boolean): TodoSyncResult {
        var conflicts = 0
        while (true) {
            val op = nextReadyOperation(store.pendingOps(), supported) ?: break
            try {
                when (op.type) {
                    "create" -> {
                        val body = op.body ?: JsonObject(emptyMap())
                        val created = api.createTodo(body)
                        store.acknowledge(op, created)
                    }

                    "update" -> {
                        val id = op.todoId
                        if (id == null) {
                            store.completePending(op)
                            continue
                        }
                        val body = op.body ?: JsonObject(emptyMap())
                        val updated = api.updateTodo(id, body)
                        store.acknowledge(op, updated)
                    }

                    "complete" -> {
                        val id = op.todoId
                        if (id == null) {
                            store.completePending(op)
                            continue
                        }
                        store.acknowledge(op, api.completeTodo(id))
                    }

                    "reopen" -> {
                        val id = op.todoId
                        if (id == null) {
                            store.completePending(op)
                            continue
                        }
                        store.acknowledge(op, api.reopenTodo(id))
                    }

                    "dismiss" -> {
                        val id = op.todoId
                        if (id == null) {
                            store.completePending(op)
                            continue
                        }
                        store.acknowledge(op, api.dismissTodo(id))
                    }

                    "delete" -> {
                        val id = op.todoId
                        if (id == null) {
                            store.completePending(op)
                            continue
                        }
                        api.deleteTodo(id)
                        store.removeItem(id)
                    }

                    else -> store.completePending(op)
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: ApiException) {
                if (e.statusCode == 409) {
                    conflicts += 1
                    store.completePending(op)
                    store.invalidateSync()
                    break
                }
                return TodoSyncResult(false, e.message ?: "同步待办失败")
            } catch (e: Exception) {
                return TodoSyncResult(false, e.message ?: "同步待办失败")
            }
        }
        if (conflicts > 0) {
            // 服务端版本更新：下次同步做全量拉取，客户端已保留用户输入。
            store.invalidateSync()
        }
        return TodoSyncResult(true)
    }
}

// Older servers ignore source IDs and would turn suggestions into open tasks.
internal fun nextReadyOperation(queue: List<TodoPendingOp>, supported: Boolean): TodoPendingOp? {
    if (supported) return queue.firstOrNull()
    val blocked = queue.filter { it.body?.containsKey("source_client_msg_id") == true }
        .mapNotNull { it.todoId }.toSet()
    return queue.firstOrNull { it.todoId !in blocked }
}
