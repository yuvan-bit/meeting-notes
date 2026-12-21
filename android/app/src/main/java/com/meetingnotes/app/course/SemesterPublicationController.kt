package com.meetingnotes.app.course

import com.meetingnotes.app.data.PersonalSyncSessionChangedException
import com.meetingnotes.app.data.PersonalSyncTransportException
import com.meetingnotes.app.data.SemesterPublicationHeader
import com.meetingnotes.app.data.SemesterPublicationPage
import com.meetingnotes.app.data.SemesterPublicationPending
import com.meetingnotes.app.data.SemesterPublicationSlotOccupiedException
import com.meetingnotes.app.data.SemesterPublicationSnapshot
import com.meetingnotes.app.data.SemesterPublicationState
import com.meetingnotes.app.data.SemesterPublicationStorageUnavailableException
import com.meetingnotes.app.data.SemesterPublicationStore
import com.meetingnotes.app.data.SemesterPublicationSync
import com.meetingnotes.app.data.SemesterPublicationTransport
import kotlinx.coroutines.CancellationException
import java.util.UUID

internal data class SemesterPublicationControllerResult(
    val status: String,
    val message: String,
    val state: SemesterPublicationState? = null,
    val page: SemesterPublicationPage? = null,
    val candidate: SemesterPublicationCandidate? = null,
    val localView: SemesterLocalView? = null,
)

private class SemesterLocalCommitUnavailableException : IllegalStateException(
    "无法确认本机课表写入结果",
)

internal class SemesterPublicationCandidate private constructor(
    val publication: SemesterPublicationSnapshot,
    val preview: SemesterPublicationPreview,
    val localView: SemesterLocalView,
    private val controllerMarker: Any,
) {
    internal fun belongsTo(marker: Any) = controllerMarker === marker
    companion object {
        internal fun create(
            publication: SemesterPublicationSnapshot, preview: SemesterPublicationPreview,
            localView: SemesterLocalView, marker: Any,
        ) = SemesterPublicationCandidate(publication, preview, localView, marker)
    }
}

/** Each caller owns one captured transport; only confirmed requests enter the shared queue. */
internal class SemesterPublicationController(
    private val store: SemesterPublicationStore,
    private val local: SemesterLocalStore,
    private val transport: SemesterPublicationTransport,
    private val onPendingSaved: () -> Unit = {},
    private val operationIdFactory: () -> String = { UUID.randomUUID().toString() },
) {
    private val marker = Any()
    private val engine = SemesterPublicationSync(store, transport)

    fun status(): SemesterPublicationControllerResult = safely {
        result("ready", state = guarded { store.snapshot() })
    }

    suspend fun publishConfirmed(displayedView: SemesterLocalView, confirmed: Boolean): SemesterPublicationControllerResult = safelySuspend {
        if (!confirmed) return@safelySuspend result("confirmation_required")
        val initial = guarded {
            requireLocalOwner(displayedView)
            local.requireCurrent(displayedView)
            store.snapshot()
        }
        if (initial.pending != null) return@safelySuspend result("slot_occupied", state = initial)
        val snapshot = displayedView.snapshot ?: return@safelySuspend result("no_timetable")
        val operationId = operationIdFactory()
        if (SemesterPublicationBridge.prepare(snapshot, operationId, 0L, true) !is SemesterPublicationPreparation.Ready) {
            return@safelySuspend result("invalid_timetable")
        }
        val base = try {
            transport.latest(snapshot.semesterId).validate().also {
                require(it.semesterId == snapshot.semesterId)
            }.revision
        } catch (error: PersonalSyncTransportException) {
            if (error.statusCode != 404) throw error
            0L
        }
        requireSession()
        val prepared = SemesterPublicationBridge.prepare(snapshot, operationId, base, true)
        if (prepared !is SemesterPublicationPreparation.Ready) return@safelySuspend result("invalid_timetable")
        guarded {
            requireLocalOwner(displayedView)
            local.requireCurrent(displayedView)
            store.enqueueConfirmed(snapshot.semesterId, displayedView.generation, prepared.operation, true)
        }
        scheduleSavedRequest()
        val synced = engine.sync()
        result(synced.status, state = guarded { store.snapshot() })
    }

    suspend fun retry(): SemesterPublicationControllerResult = safelySuspend {
        requireSession()
        val synced = engine.sync()
        result(synced.status, state = guarded { store.snapshot() })
    }

    suspend fun resumeAuthenticationConfirmed(confirmed: Boolean): SemesterPublicationControllerResult = safelySuspend {
        requireSession()
        val synced = engine.resumeAfterAuthenticationConfirmed(confirmed)
        if (confirmed) scheduleSavedRequest()
        result(synced.status, state = guarded { store.snapshot() })
    }

    private fun scheduleSavedRequest() {
        try { onPendingSaved() }
        catch (error: CancellationException) { throw error }
        catch (_: Exception) {
            // A scheduler failure must preserve the durable slot and foreground attempt.
            // Startup and periodic recovery will inspect the same slot again.
        }
    }

    fun discardConfirmed(expected: SemesterPublicationPending, confirmed: Boolean): SemesterPublicationControllerResult = safely {
        if (!confirmed) return@safely result("confirmation_required")
        val discarded = guarded { store.discardConfirmed(expected, true) }
        result(if (discarded) "discarded" else "superseded", state = guarded { store.snapshot() })
    }

    suspend fun list(cursor: String? = null, limit: Int = 100): SemesterPublicationControllerResult = safelySuspend {
        requireSession()
        require(limit in 1..100 && (cursor == null || cursor.isNotBlank() && cursor.length <= 1024))
        val page = transport.list(cursor, limit).validate()
        require(page.items.size <= limit)
        requireSession()
        result("listed", page = page)
    }

    suspend fun preview(header: SemesterPublicationHeader): SemesterPublicationControllerResult = safelySuspend {
        header.validate()
        val expected = guarded {
            local.readCurrent().also(::requireLocalOwner)
        }
        val publication = transport.get(header.semesterId, header.revision).validate()
        requireSession()
        require(publication.semesterId == header.semesterId && publication.revision == header.revision)
        require(publication.manifest.courseCount == header.courseCount && publication.manifest.lessonCount == header.lessonCount)
        val projected = SemesterPublicationBridge.preview(publication)
        if (projected !is SemesterPublicationRead.Preview) return@safelySuspend result("unsupported_timetable")
        guarded { local.requireCurrent(expected) }
        result("preview", candidate = SemesterPublicationCandidate.create(publication, projected.value, expected, marker))
    }

    fun adoptConfirmed(candidate: SemesterPublicationCandidate, confirmed: Boolean): SemesterPublicationControllerResult = safely {
        if (!confirmed) return@safely result("confirmation_required")
        requireSession()
        if (!candidate.belongsTo(marker)) return@safely result("invalid_candidate")
        val projected = SemesterPublicationBridge.preview(candidate.publication)
        if (projected !is SemesterPublicationRead.Preview || projected.value != candidate.preview) {
            return@safely result("unsupported_timetable")
        }
        val view = guarded {
            requireLocalOwner(candidate.localView)
            try {
                local.adoptConfirmed(candidate.localView, projected.value.snapshot)
            } catch (error: CancellationException) { throw error }
            catch (error: SemesterLocalSessionChangedException) { throw error }
            catch (error: SemesterOwnerMismatchException) { throw error }
            catch (error: SemesterGenerationMismatchException) { throw error }
            catch (error: PersonalSyncSessionChangedException) { throw error }
            catch (_: Exception) {
                // A failed write/read-back can follow an atomic commit; never promise the old value.
                throw SemesterLocalCommitUnavailableException()
            }
        }
        result("adopted", localView = view)
    }

    private fun requireLocalOwner(view: SemesterLocalView) {
        if (view.ownerScope != store.ownerScope || view.ownerScope != transport.ownerScope) {
            throw PersonalSyncSessionChangedException()
        }
    }

    private fun requireSession() {
        if (store.ownerScope != transport.ownerScope) throw PersonalSyncSessionChangedException()
        transport.requireCurrentSession()
    }

    private fun <T> guarded(block: () -> T): T {
        requireSession()
        return transport.withCurrentSession { requireSession(); block() }
    }

    private inline fun safely(block: () -> SemesterPublicationControllerResult): SemesterPublicationControllerResult = try {
        block()
    } catch (error: CancellationException) { throw error }
    catch (error: Exception) { failure(error) }

    private suspend fun safelySuspend(block: suspend () -> SemesterPublicationControllerResult): SemesterPublicationControllerResult = try {
        block()
    } catch (error: CancellationException) { throw error }
    catch (error: Exception) { failure(error) }

    private fun failure(error: Exception): SemesterPublicationControllerResult = result(when (error) {
        is PersonalSyncSessionChangedException, is SemesterLocalSessionChangedException,
        is SemesterOwnerMismatchException -> "session_changed"
        is SemesterGenerationMismatchException -> "local_changed"
        is SemesterLocalCommitUnavailableException -> "local_storage_unavailable"
        is SemesterPublicationSlotOccupiedException -> "slot_occupied"
        is SemesterPublicationStorageUnavailableException -> "storage_unavailable"
        is PersonalSyncTransportException -> if (error.statusCode == 404) "unavailable" else "request_failed"
        is IllegalArgumentException -> "invalid_data"
        else -> "request_failed"
    })

    private fun result(
        status: String, state: SemesterPublicationState? = null, page: SemesterPublicationPage? = null,
        candidate: SemesterPublicationCandidate? = null, localView: SemesterLocalView? = null,
    ) = SemesterPublicationControllerResult(status, when (status) {
        "ready" -> "发布队列已读取"
        "published" -> "整学期已发布，本机课表未自动替换"
        "idle" -> "暂无待发布学期"
        "conflict" -> "发布发生冲突，原请求已保留，请核对后明确处理"
        "rejected" -> "服务器未接受本次发布，原请求已保留"
        "paused" -> "连接验证已失效，请重新连接并明确恢复发布"
        "session_changed" -> "连接身份已变化，请退出课表后重新进入核对"
        "local_changed" -> "本机课表已变化，请退出课表后重新进入核对"
        "local_storage_unavailable" -> "无法确认本机课表是否已替换，请退出课表后重新进入核对"
        "storage_unavailable" -> "无法确认队列是否已保存，请重启应用后核对"
        "slot_occupied" -> "已有待发布学期，请先完成或明确弃用"
        "superseded" -> "待发布槽已改变，本次操作未覆盖新请求"
        "discarded" -> "已弃用所确认的发布请求，本机和远端课表均保留"
        "confirmation_required" -> "此操作需要明确确认"
        "no_timetable" -> "请先在本机确认并保存完整课表"
        "invalid_timetable" -> "当前课表不能完整发布，请保留原值并核对字段、钟点和时区"
        "unsupported_timetable" -> "远端课表无法完整转换，本机原课表已保留"
        "invalid_candidate" -> "预览已不属于当前窗口，请重新读取远端课表"
        "listed" -> "远端学期列表已读取"
        "preview" -> "远端课表仅供预览，尚未替换本机课表"
        "adopted" -> "已确认采用远端完整课表，原发布队列保持不变"
        "unavailable" -> "服务器尚不支持此功能，或远端课表已不可用；本机资料已保留"
        "invalid_data" -> "资料格式无法确认，原资料已保留"
        else -> "请求暂未完成，原资料和已确认的发布请求已保留"
    }, state, page, candidate, localView)
}
