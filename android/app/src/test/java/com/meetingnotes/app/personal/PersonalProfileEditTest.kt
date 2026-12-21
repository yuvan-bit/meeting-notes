package com.meetingnotes.app.personal

import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

class PersonalProfileEditTest {
    private val at = Instant.parse("2026-12-17T12:00:00Z")
    private val original = PersonalProfileVersion("original", PersonalProfileFields(names = listOf("旧")))
    private val fields = PersonalProfileFields(names = listOf("新"))
    private fun preview(history: PersonalProfileHistory?, fields: PersonalProfileFields = this.fields): PersonalProfileChangePreview {
        var sequence = 0
        return previewPersonalProfileChange(history, fields, at) { "id-" + ++sequence }
    }

    @Test
    fun firstProfileBeginsAtExactlyTheDisplayedInstant() {
        val result = preview(null)
        assertEquals("id-1", result.history.profileId)
        assertEquals("id-2", result.addedVersion.versionId)
        assertEquals(at.toString(), result.effectiveAt)
        assertEquals(at.toString(), result.addedVersion.effectiveFrom)
        assertNull(result.closedVersion)
        assertNull(result.addedVersion.effectiveUntil)
        assertEquals(PersonalProfileSelection.MissingGlobalProfile, resolvePersonalProfile(result.history, null, at.minusNanos(1)))
    }

    @Test
    fun replacementClosesOnlyTheSelectedVersionAndPreservesSourceOverrides() {
        val source = PersonalSourceProfileVersion("source-version", "source-1", PersonalSourceProfileFields(names = emptyList()))
        val history = PersonalProfileHistory("profile", listOf(original), listOf(source))
        val result = preview(history)
        assertNull(history.versions.single().effectiveUntil)
        assertEquals(original.copy(effectiveUntil = at.toString()), result.closedVersion)
        assertEquals(listOf(source), result.history.sourceVersions)
        assertEquals("original", (resolvePersonalProfile(result.history, null, at.minusNanos(1)) as PersonalProfileSelection.Resolved).globalVersionId)
        assertEquals(result.addedVersion.versionId, (resolvePersonalProfile(result.history, null, at) as PersonalProfileSelection.Resolved).globalVersionId)
    }

    @Test
    fun finiteEndAndAdjacentFutureVersionArePreserved() {
        val boundary = "2027-01-01T00:00:00Z"
        val current = original.copy(effectiveUntil = boundary)
        val future = original.copy(versionId = "future", effectiveFrom = boundary)
        val result = preview(PersonalProfileHistory("profile", listOf(current, future)))
        assertEquals(boundary, result.addedVersion.effectiveUntil)
        assertEquals(future, result.history.versions[1])
        assertEquals("future", (resolvePersonalProfile(result.history, null, Instant.parse(boundary)) as PersonalProfileSelection.Resolved).globalVersionId)
    }

    @Test
    fun missingOverlappingOrStartingAtPreviewTimeCannotBeAutomaticallyEdited() {
        for (versions in listOf(emptyList(), listOf(original, original.copy(versionId = "overlap")),
            listOf(original.copy(effectiveFrom = at.toString())),
            listOf(original.copy(effectiveUntil = at.toString())))) {
            assertThrows(IllegalArgumentException::class.java) { preview(PersonalProfileHistory("profile", versions)) }
        }
    }

    @Test
    fun futureOverlapIsNotSilentlyCarriedIntoANewVersion() {
        val future = original.copy(versionId = "future", effectiveFrom = "2026-12-18T00:00:00Z")
        assertThrows(IllegalArgumentException::class.java) { preview(PersonalProfileHistory("profile", listOf(original, future))) }
    }

    @Test
    fun readOnlyPersonalSyncCourseReferencesArePreservedButNotAdded() {
        val current = original.copy(fields = original.fields.copy(courseIds = listOf("known-personal-course")))
        val history = PersonalProfileHistory("profile", listOf(current))
        val result = preview(history, fields.copy(courseIds = current.fields.courseIds))
        assertEquals(current.fields.courseIds, result.addedVersion.fields.courseIds)
        assertThrows(IllegalArgumentException::class.java) { preview(history) }
        assertThrows(IllegalArgumentException::class.java) { preview(null, fields.copy(courseIds = listOf("publication-id"))) }
    }

    @Test
    fun reusedVersionIdIsRejectedRatherThanRewrittenOrMerged() {
        assertThrows(IllegalArgumentException::class.java) {
            previewPersonalProfileChange(PersonalProfileHistory("profile", listOf(original)), fields, at) { "original" }
        }
    }
}
