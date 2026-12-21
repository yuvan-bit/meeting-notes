package com.meetingnotes.app.data

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.*
import org.junit.Test

class SemesterPublicationNormalizationTest {
    private fun obj(value: String) = Json.parseToJsonElement(value) as JsonObject

    @Test fun semesterDefaultsAndConfirmedDataWhitespaceAreSemanticallyEquivalent() {
        val original = obj("""{"title":"　合成学期\u0085","monday":"2026-12-14","weeks":16,"timezone":"Asia/Shanghai"}""")
        val normalized = obj("""{"title":"合成学期","monday":"2026-12-14","weeks":16,"timezone":"Asia/Shanghai","periods":[]}""")
        assertTrue(equivalentSemesterPublicationData("semester", original, normalized))
        val control = obj(normalized.toString().replace("合成学期", "\\u001c合成学期"))
        assertFalse(equivalentSemesterPublicationData("semester", control, normalized))
    }

    @Test fun courseDefaultTeacherAndTrimAreEquivalentWithoutChangingContent() {
        val original = obj("""{"semester_id":"term","title":"  合成课程  "}""")
        val normalized = obj("""{"semester_id":"term","title":"合成课程","teacher":""}""")
        assertTrue(equivalentSemesterPublicationData("course", original, normalized))
        assertFalse(equivalentSemesterPublicationData("course", original,
            obj("""{"semester_id":"term","title":"另一门课","teacher":""}""")))
    }

    @Test fun lessonAbsentOptionalFieldsMatchServerNullAndEmptyDefaults() {
        val original = obj("""{"semester_id":"term","course_id":"course","date":"2026-12-17","week":1,"period_start":3,"period_end":4}""")
        val normalized = obj("""{"semester_id":"term","course_id":"course","date":"2026-12-17","week":1,"period_start":3,"period_end":4,"location":"","timezone":null,"started_at":null,"ended_at":null}""")
        assertTrue(equivalentSemesterPublicationData("lesson", original, normalized))
        assertFalse(equivalentSemesterPublicationData("lesson", original,
            obj(normalized.toString().replace("\"period_end\":4", "\"period_end\":5"))))
    }

    @Test fun utcOffsetAndFractionFormattingMatchTheSameInstant() {
        val first = obj("""{"semester_id":"term","course_id":"course","date":"2026-12-17","week":1,"timezone":"Asia/Shanghai","started_at":"2026-12-17T00:00:00.123456+00:00","ended_at":"2026-12-17T01:00:00+00:00"}""")
        val second = obj(first.toString().replace("+00:00", "Z").replace("01:00:00Z", "01:00:00.000000Z"))
        assertTrue(equivalentSemesterPublicationData("lesson", first, second))
        assertFalse(equivalentSemesterPublicationData("lesson", first,
            obj(second.toString().replace(".123456Z", ".123457Z"))))
    }

    @Test fun schoolPeriodOrderAndClocksCannotChangeDuringNormalization() {
        val first = obj("""{"title":"学期","monday":"2026-12-14","weeks":16,"timezone":"Asia/Shanghai","periods":[{"start":"08:00","end":"08:45"}]}""")
        assertTrue(equivalentSemesterPublicationData("semester", first, first))
        assertFalse(equivalentSemesterPublicationData("semester", first,
            obj(first.toString().replace("08:45", "09:00"))))
        assertFalse(equivalentSemesterPublicationData("semester", first,
            obj(first.toString().replace("Asia/Shanghai", "Asia/Tokyo"))))
    }

    @Test fun invalidScalarTypesCannotMasqueradeAsNormalizedServerData() {
        val good = obj("""{"title":"学期","monday":"2026-12-14","weeks":16,"timezone":"Asia/Shanghai"}""")
        for (number in listOf("\"16\"", "16.0", "null", "true")) {
            assertThrows(SemesterPublicationValidationException::class.java) {
                equivalentSemesterPublicationData("semester", good,
                    obj(good.toString().replace("\"weeks\":16", "\"weeks\":$number")))
            }
        }
    }

    @Test fun malformedUtcUsesAFixedErrorWithoutPrivateInputOrCause() {
        val malformed = obj("""{"semester_id":"term","course_id":"course","date":"2026-12-17","week":1,"started_at":"synthetic-private-timeZ"}""")
        val error = assertThrows(SemesterPublicationValidationException::class.java) {
            equivalentSemesterPublicationData("lesson", malformed, malformed)
        }
        assertFalse(error.toString().contains("synthetic-private"))
        assertNull(error.cause)
    }
}
