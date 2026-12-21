package com.meetingnotes.app.personal

import java.time.Instant

internal sealed interface PersonalProfileSelection {
    data object UnknownMessageTime : PersonalProfileSelection
    data object MissingGlobalProfile : PersonalProfileSelection
    data class AmbiguousGlobal(val versionIds: List<String>) : PersonalProfileSelection
    data class AmbiguousSource(val sourceId: String, val versionIds: List<String>) : PersonalProfileSelection
    data class Resolved(
        val profileId: String,
        val globalVersionId: String,
        val sourceVersionId: String?,
        val sourceId: String?,
        val fields: PersonalProfileFields,
        val direct: Boolean,
        val everyone: Boolean,
    ) : PersonalProfileSelection
}

/**
 * Read-only projection at the message occurrence time. No clock fallback, latest-version shortcut,
 * source-name matching, legacy migration, course linking, automatic write, or network operation.
 * A null source ID means only the global profile is proven; source-specific switches stay false.
 * Invalid history is rejected whole. Overlaps are retained for explicit repair, never guessed.
 */
internal fun resolvePersonalProfile(
    history: PersonalProfileHistory?,
    sourceId: String?,
    occurredAt: Instant?,
): PersonalProfileSelection {
    history?.let(PersonalProfileValidation::requireHistory)
    sourceId?.let(PersonalProfileValidation::requireSourceId)
    if (occurredAt == null) return PersonalProfileSelection.UnknownMessageTime
    if (history == null) return PersonalProfileSelection.MissingGlobalProfile
    val globals = history.versions.filter { active(it.effectiveFrom, it.effectiveUntil, occurredAt) }
    if (globals.isEmpty()) return PersonalProfileSelection.MissingGlobalProfile
    if (globals.size != 1) return PersonalProfileSelection.AmbiguousGlobal(globals.map { it.versionId })
    val sources = if (sourceId == null) emptyList() else history.sourceVersions.filter {
        it.sourceId == sourceId && active(it.effectiveFrom, it.effectiveUntil, occurredAt)
    }
    if (sources.size > 1) return PersonalProfileSelection.AmbiguousSource(sourceId!!, sources.map { it.versionId })
    val global = globals.single()
    val source = sources.singleOrNull()
    val overrides = source?.fields
    return PersonalProfileSelection.Resolved(
        profileId = history.profileId,
        globalVersionId = global.versionId,
        sourceVersionId = source?.versionId,
        sourceId = sourceId,
        fields = PersonalProfileFields(
            names = (overrides?.names ?: global.fields.names).toList(),
            classNames = (overrides?.classNames ?: global.fields.classNames).toList(),
            courseIds = (overrides?.courseIds ?: global.fields.courseIds).toList(),
            groups = (overrides?.groups ?: global.fields.groups).toList(),
            roles = (overrides?.roles ?: global.fields.roles).toList(),
        ),
        direct = overrides?.direct ?: false,
        everyone = overrides?.everyone ?: false,
    )
}

private fun active(from: String?, until: String?, at: Instant): Boolean =
    (from == null || at >= PersonalProfileValidation.parseUtc(from)) &&
        (until == null || at < PersonalProfileValidation.parseUtc(until))
