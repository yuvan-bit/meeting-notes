package com.meetingnotes.app.data

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.withLock

data class PersonalSyncResult(
    val status: String,
    val uploaded: Int = 0,
    val conflicts: Int = 0,
    val message: String? = null,
)

/**
 * A resumable protocol engine. Remote objects are staged in the store only;
 * applying a timetable or profile still needs a separate explicit preview.
 */
class PersonalSync(
    private val store: PersonalSyncStore,
    private val transport: PersonalSyncTransport,
    private val kindScope: String? = null,
) {
    suspend fun sync(maxOperations: Int = 100, maxPages: Int = 100): PersonalSyncResult = store.syncMutex.withLock {
        require(maxOperations in 1..1000 && maxPages in 1..1000)
        var uploaded = 0
        var conflicts = 0
        try {
            store.bindScope(kindScope)
            requireSession()
            store.snapshot().pausedReason?.let { reason ->
                return@withLock PersonalSyncResult("paused", message = if (reason == "authentication")
                    "请重新验证配对后继续同步" else "服务器同步基线已改变，需核对后继续")
            }
            // Finish a previously interrupted fixed-watermark round before starting another.
            var pages = 0
            do {
                val state = store.snapshot()
                requireSession()
                val page = if (kindScope == null) {
                    transport.pull(state.checkpoint, state.round?.nextCursor)
                } else {
                    transport.pullScoped(kindScope, state.checkpoint, state.round?.nextCursor)
                }
                requireSession()
                commitIfCurrent { store.applyPage(state.round, state.checkpoint, page) }
                pages++
            } while (store.snapshot().round != null && pages < maxPages)
            if (store.snapshot().round != null) {
                return@withLock PersonalSyncResult("more", message = "已保存本轮分页进度，稍后继续")
            }
            var attempted = 0
            while (attempted < maxOperations) {
                requireSession()
                val pending = store.nextPending() ?: break
                attempted++
                try {
                    val receipt = transport.submit(pending.operation)
                    requireSession()
                    commitIfCurrent { store.acknowledge(pending, receipt) }
                    uploaded++
                } catch (error: PersonalSyncConflictException) {
                    requireSession()
                    commitIfCurrent { store.recordConflict(pending, error.conflict) }
                    conflicts++
                } catch (error: PersonalSyncTransportException) {
                    if (error.statusCode !in setOf(400, 403, 422)) throw error
                    commitIfCurrent { store.recordRejected(pending, error.statusCode) }
                }
            }
            val final = store.snapshot()
            PersonalSyncResult(when {
                final.conflicts.isNotEmpty() -> "conflict"
                final.rejected.isNotEmpty() -> "needs_review"
                store.nextPending() != null -> "more"
                else -> "ok"
            }, uploaded, final.conflicts.size)
        } catch (error: CancellationException) {
            throw error
        } catch (error: PersonalSyncSessionChangedException) {
            PersonalSyncResult("session_changed", uploaded, conflicts, "配对身份已改变，已保留同步进度")
        } catch (error: PersonalSyncTransportException) {
            if (error.statusCode == 401) {
                pauseResult("authentication", uploaded, conflicts)
            } else if (error.statusCode == 400 || error.statusCode == 403) {
                // A rejected pull cursor/range must not be retried forever or silently reset.
                pauseResult("baseline", uploaded, conflicts)
            } else {
                PersonalSyncResult("retry", uploaded, conflicts, "同步暂未完成，已保留待同步资料")
            }
        } catch (error: PersonalSyncConflictException) {
            // cursor_ahead belongs to the account checkpoint, not to an object edit.
            pauseResult("baseline", uploaded, conflicts)
        } catch (error: Exception) {
            // Do not expose a rejected payload, URL, or private server error in the UI.
            PersonalSyncResult("retry", uploaded, conflicts, "同步暂未完成，原有资料和队列已保留")
        }
    }

    suspend fun resumeAfterAuthentication(): PersonalSyncResult {
        try {
            store.syncMutex.withLock {
                requireSession()
                commitIfCurrent { store.resumeAfterAuthentication() }
            }
        } catch (error: CancellationException) {
            throw error
        } catch (error: PersonalSyncSessionChangedException) {
            return PersonalSyncResult("session_changed", message = "请在当前配对下重新建立同步连接")
        } catch (error: Exception) {
            return PersonalSyncResult("retry", message = "无法恢复同步，原有资料和队列已保留")
        }
        return sync()
    }

    private fun requireSession() {
        if (transport.ownerScope != store.ownerScope) throw PersonalSyncSessionChangedException()
        transport.requireCurrentSession()
    }

    private fun <T> commitIfCurrent(block: () -> T): T {
        requireSession()
        return transport.withCurrentSession {
            if (transport.ownerScope != store.ownerScope) throw PersonalSyncSessionChangedException()
            block()
        }
    }

    private fun pauseResult(reason: String, uploaded: Int, conflicts: Int): PersonalSyncResult = try {
        commitIfCurrent { store.pause(reason) }
        PersonalSyncResult("paused", uploaded, conflicts, if (reason == "authentication")
            "配对已失效，待重新验证后继续" else "服务器同步基线已改变，需核对后继续")
    } catch (error: CancellationException) {
        throw error
    } catch (error: PersonalSyncSessionChangedException) {
        PersonalSyncResult("session_changed", uploaded, conflicts, "配对身份已改变，已保留同步进度")
    } catch (error: Exception) {
        PersonalSyncResult("retry", uploaded, conflicts, "无法保存暂停状态，原有资料和队列已保留")
    }
}
