package com.meetingnotes.app.course

import com.meetingnotes.app.data.SettingsStore
import java.time.ZoneId
import java.util.UUID

/** Pure validation also used before presenting an explicit metadata confirmation. */
internal fun validateSemesterMetadata(title: String, timezone: String): Pair<String, String> {
    val normalizedTitle = title.trim()
    val normalizedTimezone = timezone.trim()
    require(normalizedTitle.isNotBlank() && normalizedTitle.codePointCount(0, normalizedTitle.length) <= 200 &&
        title.none { it.isISOControl() }) { "学期标题须为 1 至 200 个字符，且不能包含控制字符" }
    // Match the projection's named-zone allowlist rather than accepting ZoneOffset IDs.
    require(normalizedTimezone.length in 1..100 && normalizedTimezone in ZoneId.getAvailableZoneIds() &&
        timezone.none { it.isISOControl() }) { "须明确填写有效的学校 IANA 时区" }
    return normalizedTitle to normalizedTimezone
}

/** Execute under the same owner lock used by pairing/unpairing, before taking the storage lock. */
internal interface SemesterOwnerAccess {
    fun <T> withCurrentOwner(block: (String) -> T): T
}

internal class SemesterLocalSessionChangedException : IllegalStateException(
    "连接状态已变化，请重新进入课表；原资料已保留",
)

internal class SettingsSemesterOwnerAccess(private val settings: SettingsStore) : SemesterOwnerAccess {
    override fun <T> withCurrentOwner(block: (String) -> T): T = synchronized(settings) {
        val owner = settings.localDataOwnerScope
        if (!settings.isPaired || owner.isBlank()) throw SemesterLocalSessionChangedException()
        block(owner)
    }
}

/** The owner and generation belong to exactly the content that was displayed to the user. */
internal data class SemesterLocalView(
    val ownerScope: String,
    val generation: Long,
    val snapshot: SemesterSnapshot?,
)

/**
 * One local authority, with no network calls or background migration. Construction does no I/O.
 * load() explicitly migrates the legacy input when the paired user enters the timetable.
 * Owner access holds SettingsStore/session lock before repository storage.lock. Saving uses the
 * loaded view rather than obtaining a fresh generation immediately before the commit.
 */
internal class SemesterLocalStore(
    private val storage: SemesterSnapshotStorage,
    private val owners: SemesterOwnerAccess,
    private val idFactory: () -> String = { UUID.randomUUID().toString() },
) {
    fun load(): SemesterLocalView = owners.withCurrentOwner { owner ->
        val state = repository(owner).migrateLegacy(DEFAULT_TITLE, SCHOOL_TIMEZONE, owner)
        state?.view() ?: SemesterLocalView(owner, 0L, null)
    }

    /** Read the authority without consuming legacy input or allocating identities. */
    fun readCurrent(): SemesterLocalView = owners.withCurrentOwner { owner ->
        repository(owner).loadState()?.view() ?: SemesterLocalView(owner, 0L, null)
    }

    fun requireCurrent(view: SemesterLocalView): SemesterLocalView = owners.withCurrentOwner { owner ->
        requireCurrentLocked(view, owner)
    }

    fun adoptConfirmed(view: SemesterLocalView, snapshot: SemesterSnapshot): SemesterLocalView =
        owners.withCurrentOwner { owner ->
            requireCurrentLocked(view, owner)
            repository(owner).adoptConfirmed(snapshot, view.ownerScope, view.generation).view()
        }

    fun saveConfirmed(view: SemesterLocalView, semester: Semester): SemesterLocalView =
        owners.withCurrentOwner { owner ->
            requireViewOwner(view, owner)
            repository(owner).saveConfirmed(
                semester = semester,
                title = view.snapshot?.title ?: DEFAULT_TITLE,
                timezone = view.snapshot?.timezone ?: SCHOOL_TIMEZONE,
                expectedOwnerScope = view.ownerScope,
                expectedGeneration = view.generation,
            ).view()
        }

    /** Only metadata changes: local dates, clocks, school periods and stable row IDs stay intact. */
    fun updateMetadataConfirmed(view: SemesterLocalView, title: String, timezone: String): SemesterLocalView {
        val (normalizedTitle, normalizedTimezone) = validateSemesterMetadata(title, timezone)
        return owners.withCurrentOwner { owner ->
            val current = requireCurrentLocked(view, owner)
            val snapshot = requireNotNull(current.snapshot) { "请先确认并保存完整课表" }
            repository(owner).saveConfirmed(
                semester = snapshot.semester,
                title = normalizedTitle,
                timezone = normalizedTimezone,
                expectedOwnerScope = current.ownerScope,
                expectedGeneration = current.generation,
            ).view()
        }
    }

    fun clearConfirmed(view: SemesterLocalView): SemesterLocalView = owners.withCurrentOwner { owner ->
        requireViewOwner(view, owner)
        repository(owner).clearConfirmed(view.ownerScope, view.generation).view()
    }

    private fun repository(owner: String) = SemesterRepository(storage, owner, idFactory)

    private fun requireViewOwner(view: SemesterLocalView, owner: String) {
        if (view.ownerScope != owner) throw SemesterOwnerMismatchException()
    }

    private fun requireCurrentLocked(view: SemesterLocalView, owner: String): SemesterLocalView {
        requireViewOwner(view, owner)
        val current = repository(owner).loadState()?.view() ?: SemesterLocalView(owner, 0L, null)
        if (current != view) throw SemesterGenerationMismatchException()
        return current
    }

    private fun SemesterRepositoryState.view() = SemesterLocalView(ownerScope, generation, snapshot)

    companion object {
        internal const val DEFAULT_TITLE = "我的课表"
        internal const val SCHOOL_TIMEZONE = "Asia/Shanghai"
    }
}
