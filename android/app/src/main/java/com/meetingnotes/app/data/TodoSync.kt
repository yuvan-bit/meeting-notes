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
        val pullError = pull(api, store)
        if (pullError != null) return@withLock TodoSyncResult(false, pullError)
        push(api, store)
    }

    private suspend fun pull(api: ApiClient, store: TodoStore): String? {
        var since = store.lastSyncAt()
        var cursor: String? = null
        var firstPage = true
        do {
            val page = try {
                api.listTodos(
                    scope = "all",
                    since = since,
                    limit = 200,
                    cursor = cursor,
                )
            } catch (e: ApiException) {
                return e.message ?: "同步待办失败"
            } catch (e: Exception) {
                return e.message ?: "同步待办失败"
            }
            store.applySync(page, full = since == null && firstPage)
            cursor = page.nextCursor
            firstPage = false
        } while (cursor != null)
        return null
    }

    private suspend fun push(api: ApiClient, store: TodoStore): TodoSyncResult {
        var conflicts = 0
        while (true) {
            val op = store.pendingOps().firstOrNull() ?: break
            try {
                when (op.type) {
                    "create" -> {
                        val body = op.body ?: JsonObject(emptyMap())
                        val created = api.createTodo(body)
                        store.replaceLocalId(op.todoId.orEmpty(), created)
                    }

                    "update" -> {
                        val id = op.todoId
                        if (id == null) {
                            store.completePending(op)
                            continue
                        }
                        val body = op.body ?: JsonObject(emptyMap())
                        val updated = api.updateTodo(id, body)
                        store.applyServerItem(updated)
                        store.completePending(op)
                    }

                    "complete" -> {
                        val id = op.todoId
                        if (id == null) {
                            store.completePending(op)
                            continue
                        }
                        store.applyServerItem(api.completeTodo(id))
                        store.completePending(op)
                    }

                    "reopen" -> {
                        val id = op.todoId
                        if (id == null) {
                            store.completePending(op)
                            continue
                        }
                        store.applyServerItem(api.reopenTodo(id))
                        store.completePending(op)
                    }

                    "dismiss" -> {
                        val id = op.todoId
                        if (id == null) {
                            store.completePending(op)
                            continue
                        }
                        store.applyServerItem(api.dismissTodo(id))
                        store.completePending(op)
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
