package com.meetingnotes.app.data

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.withLock

data class SemesterPublicationSyncResult(val status: String, val message: String? = null)

/** Publishes only the already confirmed slot; never downloads or adopts a timetable. */
class SemesterPublicationSync(
    private val store: SemesterPublicationStore, private val transport: SemesterPublicationTransport,
) {
    suspend fun sync(): SemesterPublicationSyncResult = store.syncMutex.withLock {
        try {
            requireSession()
            val saved = store.snapshot()
            if (saved.authenticationPaused) return@withLock result("paused")
            if (saved.conflict != null) return@withLock result("conflict")
            if (saved.rejectedStatus != null) return@withLock result("rejected")
            val pending = store.nextPending() ?: return@withLock result("idle")
            try {
                val receipt = transport.publish(pending.semesterId, pending.operation)
                val applied = commitIfCurrent { store.acknowledge(pending, receipt) }
                result(if (applied) "published" else "superseded")
            } catch (error: SemesterPublicationConflictException) {
                val applied = commitIfCurrent { store.recordConflict(pending, error.conflict) }
                result(if (applied) "conflict" else "superseded")
            } catch (error: PersonalSyncTransportException) {
                when {
                    error.statusCode == 401 -> {
                        val applied = commitIfCurrent { store.pauseAuthentication(pending) }
                        result(if (applied) "paused" else "superseded")
                    }
                    error.statusCode in SemesterPublicationStore.rejectedStatuses -> {
                        val applied = commitIfCurrent { store.recordRejected(pending, error.statusCode) }
                        result(if (applied) "rejected" else "superseded")
                    }
                    else -> result("retry")
                }
            }
        } catch (error: CancellationException) {
            throw error
        } catch (_: PersonalSyncSessionChangedException) {
            result("session_changed")
        } catch (_: SemesterPublicationStorageUnavailableException) {
            result("storage_unavailable")
        } catch (_: Exception) {
            result("retry")
        }
    }

    /** Recapture transport after re-pairing; clearing the pause requires a new user decision. */
    suspend fun resumeAfterAuthenticationConfirmed(confirmed: Boolean): SemesterPublicationSyncResult {
        val resumed = store.syncMutex.withLock {
            try {
                requireSession()
                if (!confirmed) return@withLock result("confirmation_required")
                val pending = store.snapshot().pending ?: return@withLock result("idle")
                val applied = commitIfCurrent { store.resumeAuthenticationConfirmed(pending, true) }
                if (applied) null else result("superseded")
            } catch (error: CancellationException) {
                throw error
            } catch (_: PersonalSyncSessionChangedException) {
                result("session_changed")
            } catch (_: SemesterPublicationStorageUnavailableException) {
                result("storage_unavailable")
            } catch (_: Exception) {
                result("retry")
            }
        }
        return resumed ?: sync()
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

    private fun result(status: String) = SemesterPublicationSyncResult(status, when (status) {
        "published" -> "整学期已发布，尚未自动采用远端课表"
        "idle" -> "暂无待发布学期"
        "conflict" -> "发布发生冲突，原请求已保留，请核对后明确处理"
        "rejected" -> "服务器未接受本次发布，原请求已保留"
        "paused" -> "配对已失效，请重新验证并确认恢复发布"
        "session_changed" -> "配对身份已改变，原发布进度已保留"
        "storage_unavailable" -> "无法确认队列是否已保存，请重新打开后核对"
        "superseded" -> "待发布槽已改变，本次结果未覆盖新请求"
        "confirmation_required" -> "恢复发布前需要明确确认"
        else -> "发布暂未完成，原请求和操作编号已保留"
    })
}
