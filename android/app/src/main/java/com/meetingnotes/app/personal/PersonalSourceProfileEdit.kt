package com.meetingnotes.app.personal

import java.time.Instant
import java.util.UUID

internal data class PersonalSourceProfileChangePreview(
    val effectiveAt: String,
    val sourceId: String,
    val closedVersion: PersonalSourceProfileVersion?,
    val addedVersion: PersonalSourceProfileVersion,
    val history: PersonalProfileHistory,
)

/**
 * Prepare a source override version only for an explicitly selected stable server source.
 * The complete history is returned for preview; no matching by title or local source key occurs.
 */
internal fun previewPersonalSourceProfileChange(
    history: PersonalProfileHistory,
    sourceId: String,
    fields: PersonalSourceProfileFields,
    effectiveAt: Instant,
    idFactory: () -> String = { UUID.randomUUID().toString() },
): PersonalSourceProfileChangePreview {
    PersonalProfileValidation.requireHistory(history)
    PersonalProfileValidation.requireSourceId(sourceId)
    val global = resolvePersonalProfile(history, null, effectiveAt)
    require(global is PersonalProfileSelection.Resolved) {
        "此时没有唯一有效的全局档案，请先核对完整历史"
    }
    val current = resolvePersonalProfile(history, sourceId, effectiveAt)
    require(current is PersonalProfileSelection.Resolved) {
        "此来源在当前时刻的覆盖存在重叠，请先核对完整历史"
    }
    val selected = current.sourceVersionId?.let { id ->
        history.sourceVersions.single { it.versionId == id }
    }
    if (selected?.effectiveFrom != null) {
        require(PersonalProfileValidation.parseUtc(selected.effectiveFrom) < effectiveAt) {
            "生效起点须晚于原版本开始，请重新生成预览"
        }
    }

    val at = effectiveAt.toString()
    val until = selected?.effectiveUntil?.let(PersonalProfileValidation::parseUtc)
    history.sourceVersions.asSequence()
        .filter { it.sourceId == sourceId && it.versionId != selected?.versionId }
        .forEach { other ->
            val otherStart = other.effectiveFrom?.let(PersonalProfileValidation::parseUtc)
            val otherEnd = other.effectiveUntil?.let(PersonalProfileValidation::parseUtc)
            require((until != null && otherStart != null && otherStart >= until) ||
                (otherEnd != null && otherEnd <= effectiveAt)) {
                "该来源后续有效期存在重叠，请先核对完整历史"
            }
        }

    val added = PersonalSourceProfileVersion(
        versionId = idFactory(),
        sourceId = sourceId,
        fields = fields,
        effectiveFrom = at,
        effectiveUntil = selected?.effectiveUntil,
    )
    val closed = selected?.copy(effectiveUntil = at)
    val next = history.copy(sourceVersions = history.sourceVersions.map {
        if (it.versionId == selected?.versionId) closed!! else it
    } + added)
    PersonalProfileValidation.requireHistory(next)
    return PersonalSourceProfileChangePreview(at, sourceId, closed, added, next)
}
