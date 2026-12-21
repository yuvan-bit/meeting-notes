package com.meetingnotes.app.personal

import com.meetingnotes.app.data.PersonalSyncOperation
import com.meetingnotes.app.data.PersonalSyncItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject

class PersonalProfileSyncCodecTest {
    private fun history() = PersonalProfileHistory(
        profileId = "me",
        versions = listOf(
            PersonalProfileVersion("global-old", PersonalProfileFields(
                names = listOf("旧昵称"), groups = listOf("旧组")),
                "2026-01-01T00:00:00Z", "2026-06-01T00:00:00Z"),
            PersonalProfileVersion("global-current", PersonalProfileFields(
                names = listOf("当前昵称"), courseIds = listOf("course-a")),
                "2026-06-01T00:00:00Z"),
        ),
        sourceVersions = listOf(
            PersonalSourceProfileVersion("source-old", "server-source-a",
                PersonalSourceProfileFields(groups = listOf("旧来源组"), direct = false),
                "2026-01-01T00:00:00Z", "2026-06-01T00:00:00Z"),
            PersonalSourceProfileVersion("source-current", "server-source-a",
                PersonalSourceProfileFields(groups = emptyList(), direct = false, everyone = true),
                "2026-06-01T00:00:00Z"),
        ),
    )

    @Test
    fun completeGlobalAndSourceHistoryRoundTripsWithoutLosingInheritOrClear() {
        val original = history()
        val encoded = PersonalProfileSyncCodec.encode(original)
        assertEquals(setOf("history"), encoded.keys)
        val wireHistory = encoded.getValue("history").jsonObject
        assertEquals("me", wireHistory.getValue("profile_id").let { (it as JsonPrimitive).content })
        assertEquals(2, wireHistory.getValue("versions").jsonArray.size)
        val wireSource = wireHistory.getValue("source_versions").jsonArray.last().jsonObject
        assertEquals(emptyList<String>(), wireSource.getValue("groups").jsonArray.map { (it as JsonPrimitive).content })
        assertFalse("roles" in wireSource) // null means inherit
        assertEquals(original, PersonalProfileSyncCodec.decode(encoded))
    }

    @Test
    fun completeHistoryIsAcceptedAsOneConfirmedProfileObject() {
        val encoded = PersonalProfileSyncCodec.encode(history())
        PersonalSyncOperation("sync-op", "me", "profile", baseRevision = 0,
            confirmed = true, data = encoded).validate()
    }

    @Test
    fun malformedHistoryAndIdentityMismatchAreRejectedBeforeNetworkUse() {
        val encoded = PersonalProfileSyncCodec.encode(history())
        val withUnknownField = JsonObject(encoded + ("private_token" to JsonPrimitive("synthetic")))
        assertThrows(IllegalArgumentException::class.java) { PersonalProfileSyncCodec.decode(withUnknownField) }
        assertThrows(IllegalArgumentException::class.java) {
            PersonalSyncOperation("sync-op", "another-id", "profile", baseRevision = 0,
                confirmed = true, data = encoded).validate()
        }
        val duplicateIds = history().copy(sourceVersions = listOf(
            history().sourceVersions.first().copy(versionId = "global-old")))
        assertThrows(IllegalArgumentException::class.java) { PersonalProfileSyncCodec.encode(duplicateIds) }
    }

    @Test
    fun oversizedHistoryFailsWholeObjectInsteadOfTruncating() {
        val tooLarge = history().copy(versions = List(600) { index ->
            PersonalProfileVersion("large-$index", PersonalProfileFields(names = listOf("名".repeat(100))))
        }, sourceVersions = emptyList())
        assertThrows(IllegalArgumentException::class.java) { PersonalProfileSyncCodec.encode(tooLarge) }
    }

    @Test
    fun olderSingleVersionServerProfileGetsAStablePreviewOnlyHistory() {
        val legacy = JsonObject(mapOf(
            "names" to JsonArray(listOf(JsonPrimitive("旧昵称"))),
            "class_names" to JsonArray(listOf(JsonPrimitive("一班"))),
            "groups" to JsonArray(listOf(JsonPrimitive("一组"))),
            "history" to JsonNull,
            "effective_from" to JsonPrimitive("2026-01-01T00:00:00Z"),
        ))
        val decoded = PersonalProfileSyncCodec.decodeRemoteProfile("server-profile", legacy)
        assertEquals("server-profile", decoded.profileId)
        assertEquals(listOf("旧昵称"), decoded.versions.single().fields.names)
        assertEquals(listOf("一班"), decoded.versions.single().fields.classNames)
        assertEquals("2026-01-01T00:00:00Z", decoded.versions.single().effectiveFrom)
        assertEquals(decoded, PersonalProfileSyncCodec.decodeRemoteProfile("server-profile", legacy))
        PersonalSyncItem("profile", "server-profile", 1L, legacy).validate()
    }
}
