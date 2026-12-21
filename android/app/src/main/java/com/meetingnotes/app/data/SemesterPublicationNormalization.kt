package com.meetingnotes.app.data

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull
import java.time.OffsetDateTime

/** Compare the server's documented trim/default/UTC normalization, not raw wire bytes. */
internal fun equivalentSemesterPublicationData(kind: String, first: JsonObject, second: JsonObject): Boolean =
    normalizedPublicationData(kind, first) == normalizedPublicationData(kind, second)

private fun normalizedPublicationData(kind: String, data: JsonObject): JsonObject = try {
    fun text(key: String, default: String? = null): JsonPrimitive {
        val value = data[key] ?: return JsonPrimitive(default ?: throw SemesterPublicationValidationException())
        semesterPublicationRequire(value is JsonPrimitive && value.isString)
        return JsonPrimitive((value as JsonPrimitive).content.trim(::publicationWhitespace))
    }
    fun integer(key: String): JsonPrimitive {
        val value = data[key] as? JsonPrimitive ?: throw SemesterPublicationValidationException()
        semesterPublicationRequire(!value.isString)
        return JsonPrimitive(value.intOrNull ?: throw SemesterPublicationValidationException())
    }
    fun optionalInteger(key: String) = if (data[key] == null || data[key] == JsonNull) JsonNull else integer(key)
    fun optionalText(key: String) = if (data[key] == null || data[key] == JsonNull) JsonNull else text(key)
    fun utc(key: String): kotlinx.serialization.json.JsonElement {
        if (data[key] == null || data[key] == JsonNull) return JsonNull
        val value = text(key).content
        semesterPublicationRequire(value.endsWith("Z") || value.endsWith("+00:00"))
        val instant = OffsetDateTime.parse(value.replace(' ', 'T').replace(',', '.')).toInstant()
        // Python datetime's documented wire representation has microsecond precision.
        return JsonPrimitive("${instant.epochSecond}:${instant.nano / 1_000}")
    }
    when (kind) {
        "semester" -> {
            val periods = data["periods"] ?: JsonArray(emptyList())
            semesterPublicationRequire(periods is JsonArray)
            val normalizedPeriods = (periods as JsonArray).map { period ->
                semesterPublicationRequire(period is JsonObject && period.keys == setOf("start", "end"))
                JsonObject((period as JsonObject).mapValues { (_, value) ->
                    semesterPublicationRequire(value is JsonPrimitive && value.isString)
                    JsonPrimitive((value as JsonPrimitive).content.trim(::publicationWhitespace))
                })
            }
            JsonObject(mapOf("title" to text("title"), "monday" to text("monday"),
                "weeks" to integer("weeks"), "timezone" to text("timezone"), "periods" to JsonArray(normalizedPeriods)))
        }
        "course" -> JsonObject(mapOf("semester_id" to text("semester_id"), "title" to text("title"),
            "teacher" to text("teacher", "")))
        "lesson" -> JsonObject(mapOf("semester_id" to text("semester_id"), "course_id" to text("course_id"),
            "date" to text("date"), "week" to integer("week"), "location" to text("location", ""),
            "period_start" to optionalInteger("period_start"), "period_end" to optionalInteger("period_end"),
            "timezone" to optionalText("timezone"), "started_at" to utc("started_at"), "ended_at" to utc("ended_at")))
        else -> throw SemesterPublicationValidationException()
    }
} catch (_: RuntimeException) {
    throw SemesterPublicationValidationException()
}

/** ConfirmedData/Pydantic uses Unicode whitespace, excluding Python's extra U+001C..001F. */
private fun publicationWhitespace(value: Char): Boolean = when (value.code) {
    in 0x09..0x0d, 0x20, 0x85, 0xa0, 0x1680, in 0x2000..0x200a,
    0x2028, 0x2029, 0x202f, 0x205f, 0x3000 -> true
    else -> false
}
