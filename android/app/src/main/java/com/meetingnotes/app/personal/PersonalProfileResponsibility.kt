package com.meetingnotes.app.personal

import com.meetingnotes.app.data.chat.CapturedMessage
import java.time.Instant

internal enum class PersonalProfileUndeterminedReason {
    CLEARED, UNKNOWN_MESSAGE_TIME, MISSING_GLOBAL_PROFILE, AMBIGUOUS_GLOBAL, AMBIGUOUS_SOURCE,
    INVALID_PROFILE_OR_SOURCE, INVALID_LOCAL_STATE,
}

internal sealed interface PersonalProfileResponsibilityIdentity {
    /** Only an uncreated local authority may explicitly retain the legacy per-chat path. */
    data object LegacyNotCreated : PersonalProfileResponsibilityIdentity
    data class Undetermined(val reason: PersonalProfileUndeterminedReason) : PersonalProfileResponsibilityIdentity
    data class Resolved(
        val identity: Identity,
        val profileId: String,
        val globalVersionId: String,
        val sourceVersionId: String?,
    ) : PersonalProfileResponsibilityIdentity
}

/**
 * Notification occurrence time is the only presently proven timestamp source. Do not infer a
 * stable source binding from title/hash or substitute capturedAt when postedAt is unavailable.
 */
internal fun globalProfileIdentityForMessage(
    view: PersonalProfileView,
    message: CapturedMessage,
): PersonalProfileResponsibilityIdentity {
    val occurredAt = if (message.postedAtSource == "notification" ||
        (message.postedAtSource == "manual" && message.userConfirmedTime && message.captureMethod == "manual")) {
        runCatching { message.postedAt?.let(Instant::parse) }.getOrNull()
    } else null
    val stableSourceId = message.stableSourceId.takeIf { message.captureMethod == "notification" ||
        (message.captureMethod == "manual" && message.userConfirmedTime) }
    return globalProfileIdentityForMessage(view, occurredAt, stableSourceId)
}

/**
 * This overload preserves the authority distinction lost by passing history alone. A confirmed
 * clear must not resurrect legacy app/title identities. Callers must load view under the owner
 * guard and pass null occurrence time for approximate or unproven message timestamps.
 */
internal fun globalProfileIdentityForMessage(
    view: PersonalProfileView,
    occurredAt: Instant?,
    stableSourceId: String? = null,
): PersonalProfileResponsibilityIdentity {
    if (view.generation !in 0..PersonalProfileStore.MAX_GENERATION ||
        (view.generation == 0L && view.history != null)) {
        return undetermined(PersonalProfileUndeterminedReason.INVALID_LOCAL_STATE)
    }
    if (view.history == null) {
        return if (view.generation == 0L) PersonalProfileResponsibilityIdentity.LegacyNotCreated
        else undetermined(PersonalProfileUndeterminedReason.CLEARED)
    }
    return globalProfileIdentityForMessage(view.history, occurredAt, stableSourceId)
}

/**
 * Pure responsibility adapter, never an instruction to create a todo. Selection uses the message
 * occurrence instant; unknown time, missing coverage, overlap and invalid input stay undetermined.
 * Names match existing mentions/self commitments; explicit class/group/role labels share the
 * current rule engine group matching field. Course IDs provide no recipient or role evidence.
 * No stable source means global evidence only, with source switches false. No current-time,
 * legacy hash, source title, namespace linking, or network fallback is performed.
 */
internal fun globalProfileIdentityForMessage(
    history: PersonalProfileHistory?,
    occurredAt: Instant?,
    stableSourceId: String? = null,
): PersonalProfileResponsibilityIdentity {
    val selection = try {
        resolvePersonalProfile(history, stableSourceId, occurredAt)
    } catch (_: IllegalArgumentException) {
        return undetermined(PersonalProfileUndeterminedReason.INVALID_PROFILE_OR_SOURCE)
    }
    return when (selection) {
        PersonalProfileSelection.UnknownMessageTime -> undetermined(PersonalProfileUndeterminedReason.UNKNOWN_MESSAGE_TIME)
        PersonalProfileSelection.MissingGlobalProfile -> undetermined(PersonalProfileUndeterminedReason.MISSING_GLOBAL_PROFILE)
        is PersonalProfileSelection.AmbiguousGlobal -> undetermined(PersonalProfileUndeterminedReason.AMBIGUOUS_GLOBAL)
        is PersonalProfileSelection.AmbiguousSource -> undetermined(PersonalProfileUndeterminedReason.AMBIGUOUS_SOURCE)
        is PersonalProfileSelection.Resolved -> PersonalProfileResponsibilityIdentity.Resolved(
            identity = Identity(
                names = selection.fields.names.toList(),
                groups = (selection.fields.classNames + selection.fields.groups + selection.fields.roles).distinct(),
                direct = selection.direct,
                everyone = selection.everyone,
            ),
            profileId = selection.profileId,
            globalVersionId = selection.globalVersionId,
            sourceVersionId = selection.sourceVersionId,
        )
    }
}

private fun undetermined(reason: PersonalProfileUndeterminedReason) =
    PersonalProfileResponsibilityIdentity.Undetermined(reason)
