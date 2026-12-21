package com.meetingnotes.app.course

import com.meetingnotes.app.data.OrganizationLesson
import com.meetingnotes.app.data.OrganizationTransport
import com.meetingnotes.app.data.RecordingClassification

internal sealed interface LocalLockPublication {
    data object None : LocalLockPublication
    data class Publish(val kind: String, val lessons: List<OrganizationLesson>) : LocalLockPublication
    data object AlreadyPublished : LocalLockPublication
    data class Blocked(val message: String) : LocalLockPublication
}

/** Stable lesson IDs only; titles and dates never substitute for identity. */
internal object LocalClassificationPolicy {
    fun decide(local: RecordingCourseAssociation?, remote: RecordingClassification, lessons: List<OrganizationLesson>): LocalLockPublication {
        if (local?.locked != true) return LocalLockPublication.None
        val kind = if (local.courses.isEmpty()) "unclassified" else "course"
        val ids = local.courses.map { it.semesterId to it.lessonId }.toSet()
        val mapped = ids.mapNotNull { id -> lessons.singleOrNull { it.semesterId == id.first && it.lessonId == id.second } }
        if (mapped.size != ids.size) return LocalLockPublication.Blocked("本机人工归类关联的课次尚未发布到服务器。请先发布原课表，或在本机明确解除该归类锁后重试；录音已保留。")
        if (remote.locked) {
            val remoteIds = remote.courses.map { it.semesterId to it.lessonId }.toSet()
            return if (remote.kind == kind && remoteIds == ids) LocalLockPublication.AlreadyPublished
            else LocalLockPublication.Blocked("本机与云端都有不同的人工归类。两者均已保留，请打开归类入口核对后统一。")
        }
        return LocalLockPublication.Publish(kind, mapped)
    }
}

/** Publishes a local lock before completion can queue transcript-based classification. */
internal class LocalClassificationBridge(
    private val store: RecordingCourseAssociationStore,
    private val transport: OrganizationTransport,
) {
    suspend fun publishLock(localId: String, serverId: String): RecordingClassification? {
        val captured = store.load()
        val item = captured.items.firstOrNull { it.recordingId == localId }
        if (item?.locked != true) return null
        val remote = transport.classification(serverId)
        val lessons = if (item.courses.isEmpty()) emptyList() else transport.lessons()
        check(store.load() == captured) { "本机归类已变化，请重新上传或打开归类核对；录音仍保留" }
        return when (val decision = LocalClassificationPolicy.decide(item, remote, lessons)) {
            LocalLockPublication.None -> null
            LocalLockPublication.AlreadyPublished -> remote
            is LocalLockPublication.Blocked -> throw IllegalStateException(decision.message)
            is LocalLockPublication.Publish -> {
                val saved = transport.classify(remote, decision.kind, true, decision.lessons)
                check(store.load() == captured) { "本机归类在同步期间变化，请打开本机和云端归类核对；录音仍保留" }
                saved
            }
        }
    }
}
