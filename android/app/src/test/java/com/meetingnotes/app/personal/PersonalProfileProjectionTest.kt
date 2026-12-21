package com.meetingnotes.app.personal

import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class PersonalProfileProjectionTest {
    private val at = Instant.parse("2026-12-17T12:00:00Z")
    private val baseFields = PersonalProfileFields(
        names = listOf("姓名"), classNames = listOf("一班"), courseIds = listOf("course-1"),
        groups = listOf("一组"), roles = listOf("组长"),
    )
    private fun global(
        id: String = "global-1", fields: PersonalProfileFields = baseFields,
        from: String? = null, until: String? = null,
    ) = PersonalProfileVersion(id, fields, from, until)
    private fun source(
        id: String = "override-1", sourceId: String = "source-1",
        fields: PersonalSourceProfileFields = PersonalSourceProfileFields(),
        from: String? = null, until: String? = null,
    ) = PersonalSourceProfileVersion(id, sourceId, fields, from, until)
    private fun history(
        globals: List<PersonalProfileVersion> = listOf(global()),
        sources: List<PersonalSourceProfileVersion> = emptyList(),
    ) = PersonalProfileHistory("profile-1", globals, sources)
    private fun resolved(value: PersonalProfileHistory, sourceId: String? = "source-1", time: Instant = at) =
        resolvePersonalProfile(value, sourceId, time) as PersonalProfileSelection.Resolved

    @Test
    fun globalOnlyHasNoImplicitDirectOrEveryonePermission() {
        val selected = resolved(history(), sourceId = null)
        assertEquals(baseFields, selected.fields)
        assertEquals("profile-1", selected.profileId)
        assertEquals("global-1", selected.globalVersionId)
        assertNull(selected.sourceId)
        assertNull(selected.sourceVersionId)
        assertFalse(selected.direct)
        assertFalse(selected.everyone)
    }

    @Test
    fun nullListsInheritEveryGlobalField() {
        val selected = resolved(history(sources = listOf(source())))
        assertEquals(baseFields, selected.fields)
        assertEquals("override-1", selected.sourceVersionId)
        assertFalse(selected.direct)
        assertFalse(selected.everyone)
    }

    @Test
    fun emptyListsExplicitlyClearEveryGlobalField() {
        val empty = PersonalSourceProfileFields(emptyList(), emptyList(), emptyList(), emptyList(), emptyList())
        assertEquals(PersonalProfileFields(), resolved(history(sources = listOf(source(fields = empty)))).fields)
    }

    @Test
    fun partialOverrideKeepsTheOtherFieldsSeparate() {
        val selected = resolved(history(sources = listOf(source(fields = PersonalSourceProfileFields(
            names = listOf("别名"), groups = emptyList(), roles = listOf("记录人"), direct = true,
        )))))
        assertEquals(baseFields.copy(names = listOf("别名"), groups = emptyList(), roles = listOf("记录人")), selected.fields)
        assertTrue(selected.direct)
        assertFalse(selected.everyone)
    }

    @Test
    fun differentStableSourcesAreNeverMerged() {
        val value = history(sources = listOf(
            source(fields = PersonalSourceProfileFields(names = listOf("A"), everyone = true)),
            source("override-2", "source-2", PersonalSourceProfileFields(names = listOf("B"), direct = true)),
        ))
        assertEquals(listOf("A"), resolved(value, "source-1").fields.names)
        assertEquals(listOf("B"), resolved(value, "source-2").fields.names)
        assertEquals(baseFields, resolved(value, "source-3").fields)
        assertFalse(resolved(value, "source-3").direct)
        assertFalse(resolved(value, "source-3").everyone)
    }

    @Test
    fun unprovenSourceUsesOnlyGlobalFields() {
        val value = history(sources = listOf(source(fields = PersonalSourceProfileFields(everyone = true))))
        assertFalse(resolved(value, null).everyone)
        assertNull(resolved(value, null).sourceVersionId)
    }

    @Test
    fun versionsUseOccurrenceTimeAndHalfOpenBoundariesInsteadOfListOrder() {
        val boundary = "2026-12-17T12:00:00Z"
        val value = history(listOf(
            global("new", baseFields.copy(names = listOf("新")), from = boundary),
            global("old", baseFields.copy(names = listOf("旧")), until = boundary),
        ))
        assertEquals("old", resolved(value, time = at.minusNanos(1)).globalVersionId)
        assertEquals("new", resolved(value).globalVersionId)
    }

    @Test
    fun sourceVersionEndsAtExactBoundaryAndRevertsToGlobal() {
        val value = history(sources = listOf(source(
            fields = PersonalSourceProfileFields(names = emptyList(), direct = true),
            from = "2026-12-17T11:00:00+00:00", until = "2026-12-17T12:00:00Z",
        )))
        assertTrue(resolved(value, time = at.minusSeconds(1)).direct)
        assertEquals(emptyList<String>(), resolved(value, time = at.minusSeconds(1)).fields.names)
        assertFalse(resolved(value).direct)
        assertEquals(baseFields.names, resolved(value).fields.names)
    }

    @Test
    fun unknownMessageTimeNeverFallsBackToCurrentProfile() {
        assertEquals(PersonalProfileSelection.UnknownMessageTime, resolvePersonalProfile(history(), "source-1", null))
        assertEquals(PersonalProfileSelection.UnknownMessageTime, resolvePersonalProfile(null, null, null))
    }

    @Test
    fun missingOrOutOfRangeGlobalDoesNotApplyStandaloneOverrides() {
        assertEquals(PersonalProfileSelection.MissingGlobalProfile, resolvePersonalProfile(null, "source-1", at))
        val value = history(
            globals = listOf(global(from = "2027-01-01T00:00:00Z")),
            sources = listOf(source(fields = PersonalSourceProfileFields(direct = true))),
        )
        assertEquals(PersonalProfileSelection.MissingGlobalProfile, resolvePersonalProfile(value, "source-1", at))
    }

    @Test
    fun overlappingGlobalsReturnAllAmbiguousVersionIdsWithoutChoosingLatest() {
        assertEquals(PersonalProfileSelection.AmbiguousGlobal(listOf("a", "b")),
            resolvePersonalProfile(history(listOf(global("a"), global("b"))), "source-1", at))
    }

    @Test
    fun overlappingVersionsForSelectedSourceAreAmbiguous() {
        val value = history(sources = listOf(source("a"), source("b"), source("c", "source-2")))
        assertEquals(PersonalProfileSelection.AmbiguousSource("source-1", listOf("a", "b")),
            resolvePersonalProfile(value, "source-1", at))
        assertEquals("c", resolved(value, "source-2").sourceVersionId)
    }

    @Test
    fun invalidUnusedHistoryIsRejectedWholeInsteadOfPartiallySelected() {
        val value = history(sources = listOf(source(
            sourceId = "source-2", fields = PersonalSourceProfileFields(direct = true, everyone = true),
        )))
        assertThrows(IllegalArgumentException::class.java) { resolvePersonalProfile(value, "source-1", at) }
    }

    @Test
    fun temporaryOrMalformedSourceIdIsNotAStableServerBinding() {
        for (id in listOf("local_123", "LOCAL_123", "source id", "", "a".repeat(101))) {
            assertThrows(IllegalArgumentException::class.java) { resolved(history(), id) }
            assertThrows(IllegalArgumentException::class.java) {
                PersonalProfileValidation.requireHistory(history(sources = listOf(source(sourceId = id))))
            }
        }
    }

    @Test
    fun explicitZeroOffsetIsAcceptedButOtherOffsetsOrMissingZonesAreRejected() {
        PersonalProfileValidation.requireHistory(history(listOf(global(from = "2026-12-17T12:00:00+00:00"))))
        for (time in listOf("2026-12-17T12:00:00", "2026-12-17T12:00:00+08:00", "not-a-timeZ", "0000-01-01T00:00:00Z")) {
            assertThrows(IllegalArgumentException::class.java) {
                PersonalProfileValidation.requireHistory(history(listOf(global(from = time))))
            }
        }
    }

    @Test
    fun emptyOrReverseEffectiveRangesAreRejected() {
        for (end in listOf("2026-12-17T12:00:00Z", "2026-12-17T11:59:59Z")) {
            assertThrows(IllegalArgumentException::class.java) {
                PersonalProfileValidation.requireHistory(history(listOf(global(from = at.toString(), until = end))))
            }
        }
    }

    @Test
    fun labelsHaveCountUnicodeLengthWhitespaceAndControlLimits() {
        PersonalProfileValidation.requireFields(baseFields.copy(names = listOf("😀".repeat(100))))
        for (names in listOf(listOf(""), listOf(" name"), listOf("name\n"), listOf(0.toChar().toString()),
            listOf("😀".repeat(101)), listOf(0xD800.toChar().toString()), List(21) { "name-$it" }, listOf("A", "A"))) {
            assertThrows(IllegalArgumentException::class.java) {
                PersonalProfileValidation.requireFields(baseFields.copy(names = names))
            }
        }
    }

    @Test
    fun stableIdsAndVersionIdentityAreValidatedWithoutAllocatingReplacements() {
        assertThrows(IllegalArgumentException::class.java) {
            PersonalProfileValidation.requireHistory(history().copy(profileId = "invalid id"))
        }
        assertThrows(IllegalArgumentException::class.java) {
            PersonalProfileValidation.requireHistory(history(sources = listOf(source(id = "global-1"))))
        }
        assertThrows(IllegalArgumentException::class.java) {
            PersonalProfileValidation.requireFields(baseFields.copy(courseIds = listOf("invalid course")))
        }
    }

    @Test
    fun tooManyVersionsAreRejectedInsteadOfTruncated() {
        val globals = List(PersonalProfileValidation.MAX_VERSIONS + 1) { global("version-$it") }
        assertThrows(IllegalArgumentException::class.java) { PersonalProfileValidation.requireHistory(history(globals)) }
    }

    @Test
    fun projectionCopiesCallerListsAndDoesNotInventCourseGroupOrRoleLinks() {
        val names = mutableListOf("A", "B")
        val value = history(listOf(global(fields = PersonalProfileFields(names = names))))
        val selected = resolved(value)
        names.add("C")
        assertEquals(listOf("A", "B"), selected.fields.names)
        assertTrue(selected.fields.groups.isEmpty())
        assertTrue(selected.fields.roles.isEmpty())
        assertTrue(selected.fields.courseIds.isEmpty())
    }
}
