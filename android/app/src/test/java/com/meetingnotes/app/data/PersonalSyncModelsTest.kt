package com.meetingnotes.app.data

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.*
import org.junit.Test

class PersonalSyncModelsTest {
    private val profile = Json.parseToJsonElement("""{"names":["合成名字"]}""") as JsonObject
    private fun item(revision: Long = 1L) = PersonalSyncItem("profile", "me", revision, profile)
    private fun operation(action: String = "upsert", data: JsonObject? = profile) =
        PersonalSyncOperation("synthetic-op", "me", "profile", action, 0L, data = data)

    @Test fun confirmedOperationWireNamesAndOldNullableTimestampsRemainCompatible() {
        val wire = Json.encodeToString(operation())
        val wireObject = Json.parseToJsonElement(wire) as JsonObject
        assertTrue(wireObject.containsKey("operation_id"))
        assertTrue(wireObject.containsKey("base_revision"))
        val read = Json.decodeFromString<PersonalSyncItem>(
            """{"kind":"profile","object_id":"me","revision":1,"data":{"names":["合成名字"]}}""",
        ).validate()
        assertNull(read.createdAt)
        assertNull(read.updatedAt)
        assertNull(read.deletedAt)
        assertEquals(profile, read.data)
        operation().validate()
        operation("restore").copy(baseRevision = 1L).validate()
        operation("delete", null).validate()
    }

    @Test fun unsafeRevisionsKeysAndUnconfirmedReplacementAreRejected() {
        listOf(-1L, PERSONAL_SYNC_MAX_REVISION + 1L).forEach { revision ->
            invalid { operation().copy(baseRevision = revision).validate() }
        }
        operation().copy(baseRevision = PERSONAL_SYNC_MAX_REVISION).validate()
        invalid { operation().copy(operationId = "../wrong").validate() }
        invalid { operation().copy(objectId = "含中文").validate() }
        invalid { operation().copy(kind = "school_session").validate() }
        invalid { operation().copy(confirmed = false).validate() }
        invalid { operation("upsert", null).validate() }
        invalid { operation("delete").validate() }
        invalid { operation("undelete").validate() }
    }

    @Test fun authenticationFieldsAndNestedArbitraryObjectsNeverPassTransportValidation() {
        invalid { operation(data = Json.parseToJsonElement("""{"names":[],"cookie":"synthetic"}""") as JsonObject).validate() }
        invalid { operation(data = Json.parseToJsonElement("""{"names":[{"authorization":"synthetic"}]}""") as JsonObject).validate() }
        val semester = Json.parseToJsonElement("""{"title":"合成学期","monday":"2026-12-14","weeks":16,"timezone":"Asia/Shanghai","periods":[{"start":"08:00","end":"08:45"}]}""") as JsonObject
        operation(data = semester).copy(kind = "semester").validate()
        operation(data = JsonObject(semester - "periods")).copy(kind = "semester").validate()
        invalid { operation(data = Json.parseToJsonElement("""{"title":"合成学期"}""") as JsonObject).copy(kind = "semester").validate() }
        val contaminated = Json.parseToJsonElement("""{"title":"合成学期","monday":"2026-12-14","weeks":16,"timezone":"Asia/Shanghai","periods":[{"start":"08:00","end":"08:45","session":"synthetic"}]}""") as JsonObject
        invalid { operation(data = contaminated).copy(kind = "semester").validate() }
    }

    @Test fun tombstonesCannotCarryLivePayloadOrZeroRevision() {
        item().copy(data = null, deletedAt = "2026-12-17T00:00:00Z").validate()
        invalid { item().copy(data = null).validate() }
        invalid { item().copy(deletedAt = "2026-12-17T00:00:00Z").validate() }
        invalid { item(0L).validate() }
        invalid { item().copy(data = null, deletedAt = " ").validate() }
    }

    @Test fun paginationCannotAdvanceCheckpointWithUnappliedOrOutOfOrderObjects() {
        PersonalSyncPage(listOf(item(2L)), 3L, "opaque-cursor", null).validate(1L)
        PersonalSyncPage(listOf(item(3L)), 3L, null, 3L).validate(1L)
        PersonalSyncPage(emptyList(), 3L, null, 3L).validate(3L)
        invalid { PersonalSyncPage(emptyList(), 3L, "cursor", null).validate(1L) }
        invalid { PersonalSyncPage(listOf(item(2L)), 3L, " ", null).validate(1L) }
        invalid { PersonalSyncPage(listOf(item(2L)), 3L, "cursor", 3L).validate(1L) }
        invalid { PersonalSyncPage(listOf(item(2L)), 3L, null, 3L).validate(1L) }
        invalid { PersonalSyncPage(emptyList(), 3L, null, 3L).validate(1L) }
        invalid { PersonalSyncPage(listOf(item(2L), item(2L)), 3L, "cursor", null).validate(1L) }
        invalid { PersonalSyncPage(listOf(item(3L), item(2L)), 3L, null, 3L).validate(1L) }
        invalid { PersonalSyncPage(listOf(item(4L)), 3L, null, 3L).validate(1L) }
    }

    @Test fun receiptAndConflictWatermarksMustCoverTheirObjectSnapshots() {
        PersonalSyncReceipt(true, item(), 1L).validate()
        PersonalSyncConflict("revision_conflict", item(), 1L).validate()
        PersonalSyncConflict("operation_id_reused").validate()
        PersonalSyncConflict("cursor_ahead", serverRevision = 0L).validate()
        invalid { PersonalSyncReceipt(false, item(), 1L).validate() }
        invalid { PersonalSyncReceipt(true, item(2L), 1L).validate() }
        invalid { PersonalSyncConflict("revision_conflict", item(2L), 1L).validate() }
    }

    private fun invalid(block: () -> Unit) {
        try { block(); fail("Expected protocol validation failure") } catch (_: PersonalSyncValidationException) { }
    }
}
