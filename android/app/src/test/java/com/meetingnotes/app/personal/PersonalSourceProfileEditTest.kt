package com.meetingnotes.app.personal

import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

class PersonalSourceProfileEditTest {
    private val at = Instant.parse("2026-12-17T12:00:00Z")
    private val global = PersonalProfileVersion(
        "global", PersonalProfileFields(names = listOf("全局名"), groups = listOf("全局组")),
    )

    private fun preview(
        history: PersonalProfileHistory,
        sourceId: String = "server-source",
        fields: PersonalSourceProfileFields = PersonalSourceProfileFields(),
    ): PersonalSourceProfileChangePreview {
        var sequence = 0
        return previewPersonalSourceProfileChange(history, sourceId, fields, at) { "new-${++sequence}" }
    }

    @Test
    fun explicitStableSourceCreatesACompleteVersionAndPreservesInheritVersusClear() {
        val old = PersonalSourceProfileVersion(
            "old-source-version", "server-source",
            PersonalSourceProfileFields(groups = emptyList(), direct = false),
            effectiveFrom = "2026-01-01T00:00:00Z",
        )
        val other = PersonalSourceProfileVersion("other-source-version", "other-source", PersonalSourceProfileFields())
        val original = PersonalProfileHistory("me", listOf(global), listOf(old, other))
        val before = original.sourceVersions.toList()
        val changed = preview(original, fields = PersonalSourceProfileFields(
            names = null, groups = emptyList(), everyone = true,
        ))

        assertEquals(old.copy(effectiveUntil = at.toString()), changed.closedVersion)
        assertEquals("server-source", changed.addedVersion.sourceId)
        assertNull(changed.addedVersion.fields.names) // null continues to inherit
        assertEquals(emptyList<String>(), changed.addedVersion.fields.groups) // empty explicitly clears
        assertEquals(listOf(other), changed.history.sourceVersions.filter { it.sourceId == "other-source" })
        assertEquals("old-source-version", (resolvePersonalProfile(changed.history, "server-source", at.minusNanos(1))
            as PersonalProfileSelection.Resolved).sourceVersionId)
        val now = resolvePersonalProfile(changed.history, "server-source", at) as PersonalProfileSelection.Resolved
        assertEquals("new-1", now.sourceVersionId)
        assertEquals(listOf("全局名"), now.fields.names)
        assertEquals(emptyList<String>(), now.fields.groups)
        assertEquals(false, now.direct)
        assertEquals(true, now.everyone)
        assertEquals(before, original.sourceVersions)
    }

    @Test
    fun localTemporaryIdsAndMissingOrAmbiguousGlobalProfilesAreRejected() {
        val history = PersonalProfileHistory("me", listOf(global))
        assertThrows(IllegalArgumentException::class.java) {
            preview(history, "local_title_hash")
        }
        assertThrows(IllegalArgumentException::class.java) {
            preview(history.copy(versions = emptyList()))
        }
        assertThrows(IllegalArgumentException::class.java) {
            preview(history.copy(versions = listOf(global, global.copy(versionId = "overlap"))))
        }
    }

    @Test
    fun sourceOverlapFutureCollisionAndContradictorySwitchesAreRejected() {
        val active = PersonalSourceProfileVersion("active", "server-source", PersonalSourceProfileFields())
        assertThrows(IllegalArgumentException::class.java) {
            preview(PersonalProfileHistory("me", listOf(global), listOf(active, active.copy(versionId = "overlap"))))
        }
        val future = active.copy(versionId = "future", effectiveFrom = "2026-12-18T00:00:00Z")
        assertThrows(IllegalArgumentException::class.java) {
            preview(PersonalProfileHistory("me", listOf(global), listOf(active, future)))
        }
        assertThrows(IllegalArgumentException::class.java) {
            preview(PersonalProfileHistory("me", listOf(global)), fields = PersonalSourceProfileFields(direct = true, everyone = true))
        }
    }

    @Test
    fun historyAndUnrelatedSourceVersionsAreNeverRewritten() {
        val previous = PersonalSourceProfileVersion(
            "previous", "server-source", PersonalSourceProfileFields(roles = listOf("旧角色")),
            effectiveFrom = "2026-01-01T00:00:00Z", effectiveUntil = "2026-06-01T00:00:00Z",
        )
        val other = PersonalSourceProfileVersion("other", "other-source", PersonalSourceProfileFields(names = emptyList()))
        val original = PersonalProfileHistory("me", listOf(global), listOf(previous, other))
        val changed = preview(original)
        assertEquals(previous, changed.history.sourceVersions.first())
        assertEquals(other, changed.history.sourceVersions[1])
        assertEquals(global, changed.history.versions.single())
        assertNull(changed.addedVersion.effectiveUntil)
    }
}
