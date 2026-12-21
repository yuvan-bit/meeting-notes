package com.meetingnotes.app.personal

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PersonalProfileMergeTest {
    private fun global(id: String, name: String, from: String, until: String? = null) =
        PersonalProfileVersion(id, PersonalProfileFields(names = listOf(name)), from, until)

    private fun source(id: String, sourceId: String, group: List<String>?, from: String, until: String? = null) =
        PersonalSourceProfileVersion(id, sourceId, PersonalSourceProfileFields(groups = group), from, until)

    private fun history(
        profileId: String,
        versions: List<PersonalProfileVersion>,
        sources: List<PersonalSourceProfileVersion> = emptyList(),
    ) = PersonalProfileHistory(profileId, versions, sources)

    @Test
    fun canonicalIdIsStableForAnAccountScopeAndDoesNotExposeIt() {
        val first = canonicalPersonalProfileId("[\"https://server.example\",\"account-123\"]")
        assertEquals(first, canonicalPersonalProfileId("[\"https://server.example\",\"account-123\"]"))
        assertNotEquals(first, canonicalPersonalProfileId("[\"https://server.example\",\"account-456\"]"))
        assertTrue(first.startsWith("profile_"))
        assertFalse(first.contains("account-123"))
    }

    @Test
    fun disjointConcurrentHistoryIsMergedUnderCanonicalId() {
        val baseline = global("g0", "共同昵称", "2026-01-01T00:00:00Z", "2026-02-01T00:00:00Z")
        val local = history("device-a", listOf(baseline, global("g1", "本机昵称", "2026-02-01T00:00:00Z", "2026-04-01T00:00:00Z")),
            listOf(source("s1", "server-source-a", emptyList(), "2026-02-01T00:00:00Z")))
        val remote = history("device-b", listOf(baseline, global("g2", "远端昵称", "2026-04-01T00:00:00Z")),
            listOf(source("s2", "server-source-b", listOf("远端小组"), "2026-02-01T00:00:00Z")))

        val preview = previewPersonalProfileMerge(local, remote, "same-owner-scope")
        val result = resolvePersonalProfileMerge(preview, emptyMap())

        assertTrue(preview.conflicts.isEmpty())
        assertTrue(result.unresolvedConflictIds.isEmpty())
        assertEquals(preview.canonicalProfileId, result.history?.profileId)
        assertEquals(setOf("g0", "g1", "g2"), result.history?.versions?.map { it.versionId }?.toSet())
        assertEquals(setOf("s1", "s2"), result.history?.sourceVersions?.map { it.versionId }?.toSet())
        assertEquals(emptyList<String>(), result.history?.sourceVersions?.first { it.versionId == "s1" }?.fields?.groups)
    }

    @Test
    fun overlappingVersionsRequireChoiceAndPreserveTheUnselectedFullHistory() {
        val baseline = global("g0", "共同昵称", "2026-01-01T00:00:00Z", "2026-02-01T00:00:00Z")
        val local = history("device-a", listOf(baseline, global("g1", "本机昵称", "2026-02-01T00:00:00Z")),
            listOf(source("s-local", "server-source-a", emptyList(), "2026-02-01T00:00:00Z")))
        val remote = history("device-b", listOf(baseline, global("g2", "远端昵称", "2026-02-01T00:00:00Z")),
            listOf(source("s-remote", "server-source-b", listOf("远端小组"), "2026-02-01T00:00:00Z")))

        val preview = previewPersonalProfileMerge(local, remote, "same-owner-scope")
        assertEquals(1, preview.conflicts.size)
        assertEquals(listOf("g1"), preview.conflicts.single().localVersionIds)
        assertEquals(listOf("g2"), preview.conflicts.single().remoteVersionIds)
        val unresolved = resolvePersonalProfileMerge(preview, emptyMap())
        assertNull(unresolved.history)
        assertEquals(listOf(preview.conflicts.single().id), unresolved.unresolvedConflictIds)

        val useLocal = resolvePersonalProfileMerge(preview,
            mapOf(preview.conflicts.single().id to PersonalProfileMergeChoice.LOCAL)).history!!
        assertEquals(setOf("g0", "g1"), useLocal.versions.map { it.versionId }.toSet())
        assertEquals(setOf("s-local", "s-remote"), useLocal.sourceVersions.map { it.versionId }.toSet())
        assertEquals(preview.canonicalProfileId, useLocal.profileId)

        val useRemote = resolvePersonalProfileMerge(preview,
            mapOf(preview.conflicts.single().id to PersonalProfileMergeChoice.REMOTE)).history!!
        assertEquals(setOf("g0", "g2"), useRemote.versions.map { it.versionId }.toSet())
        assertEquals(setOf("s-local", "s-remote"), useRemote.sourceVersions.map { it.versionId }.toSet())
    }

    @Test
    fun reusedVersionIdConflictsEvenWhenTheTimeRangesDoNotOverlap() {
        val local = history("device-a", listOf(global("same-id", "本机旧称", "2026-01-01T00:00:00Z", "2026-02-01T00:00:00Z")))
        val remote = history("device-b", listOf(global("same-id", "远端旧称", "2026-03-01T00:00:00Z", "2026-04-01T00:00:00Z")))
        val preview = previewPersonalProfileMerge(local, remote, "same-owner-scope")
        assertEquals(1, preview.conflicts.size)
        assertEquals(listOf("same-id"), preview.conflicts.single().localVersionIds)
        assertEquals(listOf("same-id"), preview.conflicts.single().remoteVersionIds)
    }

    @Test
    fun sourceOverlapIsScopedToTheSameStableSourceAndKeepsOverrideTriState() {
        val local = history("device-a", emptyList(), listOf(
            source("s-local", "server-source-a", null, "2026-01-01T00:00:00Z"),
        ))
        val remote = history("device-b", emptyList(), listOf(
            source("s-remote", "server-source-a", emptyList(), "2026-01-01T00:00:00Z"),
            source("s-other", "server-source-b", listOf("其他组"), "2026-01-01T00:00:00Z"),
        ))

        val preview = previewPersonalProfileMerge(local, remote, "same-owner-scope")
        assertEquals(1, preview.conflicts.size)
        assertEquals(listOf("source:server-source-a"), preview.conflicts.single().scopes)
        val merged = resolvePersonalProfileMerge(preview,
            mapOf(preview.conflicts.single().id to PersonalProfileMergeChoice.LOCAL)).history!!
        assertNull(merged.sourceVersions.single { it.versionId == "s-local" }.fields.groups)
        assertEquals(listOf("其他组"), merged.sourceVersions.single { it.versionId == "s-other" }.fields.groups)
    }

    @Test
    fun emptyAndOneSidedHistoriesAreHandledWithoutInventingData() {
        val empty = previewPersonalProfileMerge(null, null, "same-owner-scope")
        assertNull(resolvePersonalProfileMerge(empty, emptyMap()).history)

        val onlyLocal = history("random-device-id", listOf(global("g1", "本人", "2026-01-01T00:00:00Z")))
        val preview = previewPersonalProfileMerge(onlyLocal, null, "same-owner-scope")
        val imported = resolvePersonalProfileMerge(preview, emptyMap()).history!!
        assertEquals(preview.canonicalProfileId, imported.profileId)
        assertEquals(listOf("g1"), imported.versions.map { it.versionId })
    }
}
