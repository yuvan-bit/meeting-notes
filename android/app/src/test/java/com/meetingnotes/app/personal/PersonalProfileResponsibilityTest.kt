package com.meetingnotes.app.personal

import com.meetingnotes.app.data.chat.CapturedMessage
import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PersonalProfileResponsibilityTest {
    private val at = Instant.parse("2026-12-17T12:00:00Z")
    private val fields = PersonalProfileFields(
        names = listOf("本人"), classNames = listOf("一班"), courseIds = listOf("course-1"),
        groups = listOf("第二组"), roles = listOf("组长"),
    )
    private val version = PersonalProfileVersion("global-1", fields)
    private fun history(
        versions: List<PersonalProfileVersion> = listOf(version),
        sources: List<PersonalSourceProfileVersion> = emptyList(),
    ) = PersonalProfileHistory("profile-1", versions, sources)
    private fun resolved(
        history: PersonalProfileHistory = history(), sourceId: String? = null, time: Instant = at,
    ) = globalProfileIdentityForMessage(history, time, sourceId) as PersonalProfileResponsibilityIdentity.Resolved
    private fun unknown(reason: PersonalProfileUndeterminedReason) = PersonalProfileResponsibilityIdentity.Undetermined(reason)

    @Test
    fun namesAndExplicitClassGroupRoleEvidenceMapToExistingRuleFields() {
        val result = resolved()
        assertEquals(Identity(listOf("本人"), listOf("一班", "第二组", "组长")), result.identity)
        assertEquals("profile-1", result.profileId)
        assertEquals("global-1", result.globalVersionId)
        assertNull(result.sourceVersionId)
        assertFalse(result.identity.groups.contains("course-1"))
    }

    @Test
    fun matchingLabelsAcrossFieldsAreDeduplicatedWithoutAddingNewLabels() {
        val data = fields.copy(classNames = listOf("一班", "组长"), groups = listOf("第二组", "一班"), roles = listOf("组长"))
        assertEquals(listOf("一班", "组长", "第二组"), resolved(history(listOf(version.copy(fields = data)))).identity.groups)
    }

    @Test
    fun unknownSourceIgnoresAllSourceOverridesAndSourcePermissions() {
        val source = PersonalSourceProfileVersion("override-1", "source-1", PersonalSourceProfileFields(
            names = listOf("来源姓名"), groups = emptyList(), everyone = true,
        ))
        val result = resolved(history(sources = listOf(source)))
        assertEquals(listOf("本人"), result.identity.names)
        assertEquals(listOf("一班", "第二组", "组长"), result.identity.groups)
        assertFalse(result.identity.direct)
        assertFalse(result.identity.everyone)
        assertNull(result.sourceVersionId)
    }

    @Test
    fun explicitlyBoundSourceHonorsInheritanceClearAndSourceOnlyPermissions() {
        val source = PersonalSourceProfileVersion("override-1", "source-1", PersonalSourceProfileFields(
            names = listOf("来源姓名"), classNames = emptyList(), groups = null, roles = emptyList(), direct = true,
        ))
        val result = resolved(history(sources = listOf(source)), "source-1")
        assertEquals(Identity(listOf("来源姓名"), listOf("第二组"), direct = true), result.identity)
        assertEquals("override-1", result.sourceVersionId)
    }

    @Test
    fun anotherStableSourceNeverBorrowsAnExistingSourceOverride() {
        val source = PersonalSourceProfileVersion("override-1", "source-1", PersonalSourceProfileFields(everyone = true))
        val result = resolved(history(sources = listOf(source)), "source-2")
        assertFalse(result.identity.everyone)
        assertNull(result.sourceVersionId)
    }

    @Test
    fun messageOccurrenceUsesHistoricalVersionAndHalfOpenBoundary() {
        val old = version.copy(effectiveUntil = at.toString())
        val new = version.copy(versionId = "global-2", fields = fields.copy(roles = emptyList()), effectiveFrom = at.toString())
        val value = history(listOf(new, old))
        assertEquals("global-1", resolved(value, time = at.minusNanos(1)).globalVersionId)
        val current = resolved(value)
        assertEquals("global-2", current.globalVersionId)
        assertEquals(listOf("一班", "第二组"), current.identity.groups)
    }

    @Test
    fun unknownMessageTimeIsNotReplacedByCurrentTimeOrLegacyIdentity() {
        assertEquals(unknown(PersonalProfileUndeterminedReason.UNKNOWN_MESSAGE_TIME),
            globalProfileIdentityForMessage(history(), null))
    }

    @Test
    fun absentOrOutOfRangeGlobalHasNoIdentityFallback() {
        assertEquals(unknown(PersonalProfileUndeterminedReason.MISSING_GLOBAL_PROFILE),
            globalProfileIdentityForMessage(null as PersonalProfileHistory?, at))
        assertEquals(unknown(PersonalProfileUndeterminedReason.MISSING_GLOBAL_PROFILE),
            globalProfileIdentityForMessage(history(listOf(version.copy(effectiveFrom = "2027-01-01T00:00:00Z"))), at))
        assertEquals(unknown(PersonalProfileUndeterminedReason.MISSING_GLOBAL_PROFILE),
            globalProfileIdentityForMessage(history(emptyList()), at))
    }

    @Test
    fun globalAndSelectedSourceAmbiguitiesRemainExplicitlyUndetermined() {
        assertEquals(unknown(PersonalProfileUndeterminedReason.AMBIGUOUS_GLOBAL),
            globalProfileIdentityForMessage(history(listOf(version, version.copy(versionId = "other"))), at))
        val first = PersonalSourceProfileVersion("override-1", "source-1", PersonalSourceProfileFields())
        val second = first.copy(versionId = "override-2")
        assertEquals(unknown(PersonalProfileUndeterminedReason.AMBIGUOUS_SOURCE),
            globalProfileIdentityForMessage(history(sources = listOf(first, second)), at, "source-1"))
        assertTrue(globalProfileIdentityForMessage(history(sources = listOf(first, second)), at, null)
            is PersonalProfileResponsibilityIdentity.Resolved)
    }

    @Test
    fun invalidHistoryAndUnprovenSourceIdsDoNotThrowOrGrantAnIdentity() {
        for (id in listOf("local_temporary", "invalid id", "")) {
            assertEquals(unknown(PersonalProfileUndeterminedReason.INVALID_PROFILE_OR_SOURCE),
                globalProfileIdentityForMessage(history(), at, id))
        }
        val invalid = history(listOf(version.copy(fields = fields.copy(names = listOf("")))))
        assertEquals(unknown(PersonalProfileUndeterminedReason.INVALID_PROFILE_OR_SOURCE),
            globalProfileIdentityForMessage(invalid, at))
    }

    @Test
    fun onlyUncreatedAuthorityExplicitlyPermitsTheLegacyPath() {
        assertEquals(PersonalProfileResponsibilityIdentity.LegacyNotCreated,
            globalProfileIdentityForMessage(PersonalProfileView("owner", 0, null), at))
        assertEquals(PersonalProfileResponsibilityIdentity.LegacyNotCreated,
            globalProfileIdentityForMessage(PersonalProfileView("owner", 0, null), null))
        assertEquals(unknown(PersonalProfileUndeterminedReason.CLEARED),
            globalProfileIdentityForMessage(PersonalProfileView("owner", 1, null), at))
        assertEquals(unknown(PersonalProfileUndeterminedReason.CLEARED),
            globalProfileIdentityForMessage(PersonalProfileView("owner", 4, null), null))
    }

    @Test
    fun existingHistoryEvenWithoutAnyVersionNeverEnablesLegacyFallback() {
        assertEquals(unknown(PersonalProfileUndeterminedReason.MISSING_GLOBAL_PROFILE),
            globalProfileIdentityForMessage(PersonalProfileView("owner", 1, history(emptyList())), at))
    }

    @Test
    fun invalidGenerationOrHistoryAtGenerationZeroIsUndetermined() {
        for (view in listOf(PersonalProfileView("owner", -1, null),
            PersonalProfileView("owner", PersonalProfileStore.MAX_GENERATION + 1, null),
            PersonalProfileView("owner", 0, history()))) {
            assertEquals(unknown(PersonalProfileUndeterminedReason.INVALID_LOCAL_STATE),
                globalProfileIdentityForMessage(view, at))
        }
    }

    @Test
    fun resolvedExistingViewKeepsTheSameExplicitVersionAndEvidence() {
        assertEquals(resolved(), globalProfileIdentityForMessage(PersonalProfileView("owner", 3, history()), at))
    }

    private fun message(postedAt: String? = at.toString(), source: String = "notification") = CapturedMessage(
        clientMsgId = "synthetic-message", app = "synthetic", title = "source-1", text = "本人请提交材料",
        postedAt = postedAt, postedAtSource = source, capturedAt = at.toString(),
    )

    @Test
    fun notificationTimestampGateUsesPostedAtForHistoricalSelection() {
        val old = version.copy(effectiveUntil = at.toString())
        val new = version.copy(versionId = "global-2", effectiveFrom = at.toString())
        val view = PersonalProfileView("owner", 2, history(listOf(old, new)))
        val result = globalProfileIdentityForMessage(view, message(at.minusSeconds(1).toString()))
            as PersonalProfileResponsibilityIdentity.Resolved
        assertEquals("global-1", result.globalVersionId)
        assertEquals("global-2", (globalProfileIdentityForMessage(view, message())
            as PersonalProfileResponsibilityIdentity.Resolved).globalVersionId)
    }

    @Test
    fun approximateAndUnrecognizedTimestampSourcesRemainUnknownEvenWithValidPostedAt() {
        val view = PersonalProfileView("owner", 1, history())
        for (source in listOf("approx", "", "server", "import", "Notification", "notification ")) {
            assertEquals(unknown(PersonalProfileUndeterminedReason.UNKNOWN_MESSAGE_TIME),
                globalProfileIdentityForMessage(view, message(source = source)))
        }
    }

    @Test
    fun missingOrInvalidNotificationTimestampNeverUsesCaptureTime() {
        val view = PersonalProfileView("owner", 1, history())
        for (postedAt in listOf(null, "", "not-a-time", "2026-12-17T12:00:00")) {
            assertEquals(unknown(PersonalProfileUndeterminedReason.UNKNOWN_MESSAGE_TIME),
                globalProfileIdentityForMessage(view, message(postedAt)))
        }
    }

    @Test
    fun messageAdapterNeverTreatsTitleAsStableSourceOrEnablesSourcePermissions() {
        val source = PersonalSourceProfileVersion("override-1", "source-1", PersonalSourceProfileFields(
            names = listOf("来源姓名"), direct = true,
        ))
        val view = PersonalProfileView("owner", 1, history(sources = listOf(source)))
        val result = globalProfileIdentityForMessage(view, message()) as PersonalProfileResponsibilityIdentity.Resolved
        assertEquals(listOf("本人"), result.identity.names)
        assertFalse(result.identity.direct)
        assertFalse(result.identity.everyone)
        assertNull(result.sourceVersionId)
    }

    @Test
    fun messageAdapterUsesOnlyParserSuppliedStableServerSourceId() {
        val source = PersonalSourceProfileVersion("override-1", "source-1", PersonalSourceProfileFields(
            names = listOf("来源姓名"), direct = true,
        ))
        val view = PersonalProfileView("owner", 1, history(sources = listOf(source)))
        val selected = globalProfileIdentityForMessage(view, message().copy(stableSourceId = "source-1"))
            as PersonalProfileResponsibilityIdentity.Resolved
        assertEquals(listOf("来源姓名"), selected.identity.names)
        assertTrue(selected.identity.direct)
        assertEquals("override-1", selected.sourceVersionId)

        val manual = message().copy(captureMethod = "manual", stableSourceId = "source-1")
        val ignored = globalProfileIdentityForMessage(view, manual) as PersonalProfileResponsibilityIdentity.Resolved
        assertEquals(listOf("本人"), ignored.identity.names)
        assertFalse(ignored.identity.direct)
        assertNull(ignored.sourceVersionId)
    }

    @Test
    fun timestampGatePreservesTheExplicitNotCreatedVersusClearedAuthority() {
        val approximate = message(source = "approx")
        assertEquals(PersonalProfileResponsibilityIdentity.LegacyNotCreated,
            globalProfileIdentityForMessage(PersonalProfileView("owner", 0, null), approximate))
        assertEquals(unknown(PersonalProfileUndeterminedReason.CLEARED),
            globalProfileIdentityForMessage(PersonalProfileView("owner", 1, null), approximate))
    }
}
