package com.meetingnotes.app.personal

import java.time.Instant
import java.util.UUID

internal data class PersonalProfileChangePreview(
    val effectiveAt: String,
    val closedVersion: PersonalProfileVersion?,
    val addedVersion: PersonalProfileVersion,
    val history: PersonalProfileHistory,
)

/**
 * Prepare an explicit replacement preview without I/O. A current global version is split at
 * the displayed UTC instant; its original end and every unrelated version stay intact.
 * Missing or ambiguous existing history needs explicit repair outside this first editor.
 */
internal fun previewPersonalProfileChange(
    history: PersonalProfileHistory?,
    fields: PersonalProfileFields,
    effectiveAt: Instant,
    idFactory: () -> String = { UUID.randomUUID().toString() },
): PersonalProfileChangePreview {
    history?.let(PersonalProfileValidation::requireHistory)
    PersonalProfileValidation.requireFields(fields)
    val selected = if (history == null) null else {
        val selection = resolvePersonalProfile(history, null, effectiveAt)
        require(selection is PersonalProfileSelection.Resolved) { "此时的全局档案缺失或存在重叠，请先核对完整历史" }
        history.versions.single { it.versionId == selection.globalVersionId }
    }
    // Course references are intentionally read-only until the namespace has an explicit picker.
    require(fields.courseIds == (selected?.fields?.courseIds ?: emptyList<String>())) { "课程引用须由明确的个人同步课程入口管理" }
    val at = effectiveAt.toString()
    if (selected?.effectiveFrom != null) {
        require(PersonalProfileValidation.parseUtc(selected.effectiveFrom) < effectiveAt) { "生效起点须晚于原版本开始，请重新生成预览" }
    }
    // Preserve the selected version coverage, and do not create a new future ambiguity.
    val until = selected?.effectiveUntil?.let(PersonalProfileValidation::parseUtc)
    history?.versions?.filter { it.versionId != selected?.versionId }?.forEach { other ->
        val otherStart = other.effectiveFrom?.let(PersonalProfileValidation::parseUtc)
        val otherEnd = other.effectiveUntil?.let(PersonalProfileValidation::parseUtc)
        require((until != null && otherStart != null && otherStart >= until) ||
            (otherEnd != null && otherEnd <= effectiveAt)) { "后续有效期存在重叠，请先核对完整历史" }
    }
    val profileId = history?.profileId ?: idFactory()
    val added = PersonalProfileVersion(idFactory(), fields, at, selected?.effectiveUntil)
    val closed = selected?.copy(effectiveUntil = at)
    val next = PersonalProfileHistory(
        profileId = profileId,
        versions = (history?.versions ?: emptyList()).map { if (it.versionId == selected?.versionId) closed!! else it } + added,
        sourceVersions = history?.sourceVersions ?: emptyList(),
    )
    PersonalProfileValidation.requireHistory(next)
    return PersonalProfileChangePreview(at, closed, added, next)
}
