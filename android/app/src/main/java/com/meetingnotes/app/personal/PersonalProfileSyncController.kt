package com.meetingnotes.app.personal

import com.meetingnotes.app.data.PersonalSync
import com.meetingnotes.app.data.PersonalSyncConflictException
import com.meetingnotes.app.data.PersonalSyncItem
import com.meetingnotes.app.data.PersonalSyncResult
import com.meetingnotes.app.data.PersonalSyncSessionChangedException
import com.meetingnotes.app.data.PersonalSyncStore
import com.meetingnotes.app.data.PersonalSyncTransport
import com.meetingnotes.app.data.PersonalSyncTransportException
import kotlinx.serialization.json.JsonNull

internal class PersonalProfileSyncException(message: String) : IllegalStateException(message)

internal data class PersonalProfileSyncPrepared(
    val localView: PersonalProfileView,
    val targetObjectId: String,
    val remoteItem: PersonalSyncItem?,
    val remoteHistory: PersonalProfileHistory?,
    val preview: PersonalProfileMergePreview,
    val conflictPending: Boolean,
)

internal data class PersonalProfileSyncApplied(
    val savedView: PersonalProfileView,
    val outboxSaved: Boolean,
    val result: PersonalSyncResult?,
)

/** Manual-only profile sync. Construction and opening the dialog do not perform network I/O. */
internal class PersonalProfileSyncController(
    private val profiles: PersonalProfileStore,
    private val outbox: PersonalSyncStore,
    private val transport: PersonalSyncTransport,
) {
    private val engine = PersonalSync(outbox, transport, kindScope = "profile")

    suspend fun prepare(): PersonalProfileSyncPrepared {
        requireCurrentSession()
        val result = engine.sync()
        requireCurrentSession()
        if (result.status !in setOf("ok", "conflict", "needs_review")) {
            throw PersonalProfileSyncException(result.message ?: when (result.status) {
                "more" -> "服务器资料较多，本轮只保存了分页进度，请再次手动检查。"
                "needs_review" -> "已有同步请求被服务器拒绝，请先检查原请求状态。"
                "paused" -> "个人档案同步已暂停，请检查配对或服务器同步基线。"
                "session_changed" -> "账号连接已变化，请重新打开档案后再试。"
                else -> "暂时无法读取服务器档案，原资料和同步队列已保留。"
            })
        }
        val state = outbox.snapshot()
        if (state.pausedReason != null) throw PersonalProfileSyncException(
            if (state.pausedReason == "authentication") "配对凭据已失效，档案和同步队列均已保留。"
            else "服务器同步基线需要核对，档案和同步队列均已保留。",
        )
        val profileRejected = state.rejected.any { rejected -> state.pending.any {
            it.operation.operationId == rejected.operationId && it.operation.kind == "profile"
        } }
        val live = state.shadow.filter { it.kind == "profile" && it.deletedAt == null }
        if (live.size > 1) throw PersonalProfileSyncException("服务器返回多个全局本人档案，未更改本机资料。")

        val localView = profiles.load()
        if (localView.ownerScope != transport.ownerScope || localView.ownerScope != outbox.ownerScope) {
            throw PersonalSyncSessionChangedException()
        }
        val remote = live.singleOrNull()
        val deterministicId = canonicalPersonalProfileId(transport.ownerScope)
        val profileTombstones = state.shadow.filter { it.kind == "profile" && it.deletedAt != null }
        if (profileTombstones.size > 1) {
            throw PersonalProfileSyncException("服务器存在多个已删除的全局本人档案，未更改本机资料。")
        }
        val tombstone = profileTombstones.singleOrNull()
        if (remote != null && tombstone != null && tombstone.objectId != remote.objectId) {
            throw PersonalProfileSyncException("服务器同时存在档案和其他档案删除记录，需先人工核对。")
        }
        val targetId = remote?.objectId ?: tombstone?.objectId ?: deterministicId
        val remoteHistory = remote?.let { item ->
            val data = item.data ?: throw PersonalProfileSyncException("服务器档案内容不可用，未更改本机资料。")
            PersonalProfileSyncCodec.decodeRemoteProfile(item.objectId, data)
        }
        val existingConflict = state.conflicts.singleOrNull {
            it.operation.kind == "profile" && it.operation.objectId == targetId
        }
        if (state.conflicts.any { it.operation.kind == "profile" && it.operation.objectId != targetId }) {
            throw PersonalProfileSyncException("服务器档案对象 ID 已变化，原待处理请求已保留。")
        }
        val preview = previewPersonalProfileMerge(
            local = localView.history,
            remote = remoteHistory,
            ownerScope = transport.ownerScope,
            existingServerProfileId = remote?.objectId ?: tombstone?.objectId,
        )
        return PersonalProfileSyncPrepared(
            localView = localView,
            targetObjectId = targetId,
            remoteItem = remote ?: tombstone,
            remoteHistory = remoteHistory,
            preview = preview,
            conflictPending = existingConflict != null || profileRejected,
        )
    }

    /** Saves the explicitly previewed local history before recording or sending its outbox item. */
    suspend fun confirm(
        prepared: PersonalProfileSyncPrepared,
        choices: Map<String, PersonalProfileMergeChoice>,
    ): PersonalProfileSyncApplied {
        requireCurrentSession()
        val merged = resolvePersonalProfileMerge(prepared.preview, choices)
        if (merged.unresolvedConflictIds.isNotEmpty()) {
            throw PersonalProfileSyncException("请先为每组冲突选择保留本机或服务器版本。")
        }
        val candidate = merged.history
        if (candidate == null) {
            return PersonalProfileSyncApplied(profiles.requireCurrent(prepared.localView), false, null)
        }
        require(candidate.profileId == prepared.targetObjectId) { "档案 ID 与服务器预览不一致，请重新检查。" }
        // Validate size and wire constraints before persisting either local state or an outbox edit.
        val payload = PersonalProfileSyncCodec.encode(candidate)
        val current = if (prepared.localView.history == candidate) {
            profiles.requireCurrent(prepared.localView)
        } else {
            profiles.replaceConfirmed(prepared.localView, candidate, confirmed = true)
        }
        requireCurrentSession()

        val state = outbox.snapshot()
        val priorFailure = state.conflicts.singleOrNull {
            it.operation.kind == "profile" && it.operation.objectId == prepared.targetObjectId
        }
        val rejected = state.rejected.any { failure ->
            state.pending.any { it.operation.operationId == failure.operationId &&
                it.operation.kind == "profile" && it.operation.objectId == prepared.targetObjectId }
        }
        val remoteIsSame = prepared.remoteHistory == candidate && prepared.remoteItem?.deletedAt == null
        if (remoteIsSame) {
            if (priorFailure != null || rejected) {
                outbox.acceptRemoteConfirmed("profile", prepared.targetObjectId, confirmed = true)
            }
            return PersonalProfileSyncApplied(current, outboxSaved = priorFailure != null || rejected, result = null)
        }

        if (priorFailure != null || rejected) {
            outbox.resolveWithConfirmed(
                kind = "profile", objectId = prepared.targetObjectId, data = payload,
                restore = prepared.remoteItem?.deletedAt != null, confirmed = true,
            )
        } else if (prepared.remoteItem?.deletedAt != null) {
            outbox.restoreConfirmed("profile", prepared.targetObjectId, payload, confirmed = true)
        } else {
            outbox.editConfirmed("profile", prepared.targetObjectId, payload, confirmed = true)
        }
        val result = engine.sync()
        requireCurrentSession()
        return PersonalProfileSyncApplied(current, outboxSaved = true, result = result)
    }

    private fun requireCurrentSession() {
        try {
            transport.requireCurrentSession()
            if (transport.ownerScope != outbox.ownerScope) throw PersonalSyncSessionChangedException()
        } catch (_: PersonalSyncTransportException) {
            throw PersonalProfileSyncException("服务器连接尚未就绪或配对已失效，原档案保持不变。")
        }
    }
}
