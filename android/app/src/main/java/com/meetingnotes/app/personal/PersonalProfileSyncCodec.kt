package com.meetingnotes.app.personal

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.jsonObject

@Serializable
private data class PersonalProfileSyncEnvelope(val history: PersonalProfileSyncHistory)

@Serializable
private data class LegacyPersonalProfileSyncData(
    val names: List<String> = emptyList(),
    @SerialName("class_names") val classNames: List<String> = emptyList(),
    @SerialName("course_ids") val courseIds: List<String> = emptyList(),
    val groups: List<String> = emptyList(),
    val roles: List<String> = emptyList(),
    @SerialName("effective_from") val effectiveFrom: String? = null,
    @SerialName("effective_until") val effectiveUntil: String? = null,
)

@Serializable
private data class PersonalProfileSyncHistory(
    @SerialName("profile_id") val profileId: String,
    val versions: List<PersonalProfileSyncVersion>,
    @SerialName("source_versions") val sourceVersions: List<PersonalSourceProfileSyncVersion>,
)

@Serializable
private data class PersonalProfileSyncVersion(
    @SerialName("version_id") val versionId: String,
    val names: List<String>,
    @SerialName("class_names") val classNames: List<String>,
    @SerialName("course_ids") val courseIds: List<String>,
    val groups: List<String>,
    val roles: List<String>,
    @SerialName("effective_from") val effectiveFrom: String? = null,
    @SerialName("effective_until") val effectiveUntil: String? = null,
)

@Serializable
private data class PersonalSourceProfileSyncVersion(
    @SerialName("version_id") val versionId: String,
    @SerialName("source_id") val sourceId: String,
    val names: List<String>? = null,
    @SerialName("class_names") val classNames: List<String>? = null,
    @SerialName("course_ids") val courseIds: List<String>? = null,
    val groups: List<String>? = null,
    val roles: List<String>? = null,
    val direct: Boolean? = null,
    val everyone: Boolean? = null,
    @SerialName("effective_from") val effectiveFrom: String? = null,
    @SerialName("effective_until") val effectiveUntil: String? = null,
)

/** Preserves the entire immutable local history in one bounded personal-sync profile object. */
internal object PersonalProfileSyncCodec {
    private const val MAX_WIRE_BYTES = 32 * 1024
    private val json = Json {
        encodeDefaults = true
        explicitNulls = false
        ignoreUnknownKeys = false
    }

    fun encode(history: PersonalProfileHistory): JsonObject {
        PersonalProfileValidation.requireHistory(history)
        val element = json.encodeToJsonElement(PersonalProfileSyncEnvelope(toWire(history)))
        require(element.toString().toByteArray(Charsets.UTF_8).size <= MAX_WIRE_BYTES) {
            "档案完整历史超过同步接口支持范围"
        }
        return element.jsonObject
    }

    fun decode(data: JsonObject): PersonalProfileHistory {
        require(data.keys == setOf("history")) { "同步档案必须是完整历史对象" }
        require(data.toString().toByteArray(Charsets.UTF_8).size <= MAX_WIRE_BYTES) {
            "档案完整历史超过同步接口支持范围"
        }
        val wire = json.decodeFromJsonElement<PersonalProfileSyncEnvelope>(data).history
        return wire.toLocal().also(PersonalProfileValidation::requireHistory)
    }

    /** Reads the server's earlier single-version profile payload into an explicit full history. */
    fun decodeRemoteProfile(objectId: String, data: JsonObject): PersonalProfileHistory {
        PersonalProfileValidation.requireProfileId(objectId)
        val history = data["history"]
        if (history != null && history !is JsonNull) {
            val decoded = decode(JsonObject(mapOf("history" to history)))
            require(decoded.profileId == objectId) { "服务器档案对象与完整历史 ID 不符" }
            return decoded
        }
        val legacyFields = setOf("names", "class_names", "course_ids", "groups", "roles", "effective_from", "effective_until")
        require(data.keys.all { it in legacyFields || (it == "history" && data[it] is JsonNull) }) {
            "服务器档案字段超出本机支持范围"
        }
        val legacy = json.decodeFromJsonElement<LegacyPersonalProfileSyncData>(JsonObject(data.filterKeys { it != "history" }))
        val versionId = "legacy_" + sha256Hex(json.encodeToString(legacy)).take(20)
        val converted = PersonalProfileHistory(
            profileId = objectId,
            versions = listOf(PersonalProfileVersion(
                versionId = versionId,
                fields = PersonalProfileFields(legacy.names, legacy.classNames, legacy.courseIds, legacy.groups, legacy.roles),
                effectiveFrom = legacy.effectiveFrom,
                effectiveUntil = legacy.effectiveUntil,
            )),
        )
        PersonalProfileValidation.requireHistory(converted)
        return converted
    }

    private fun toWire(history: PersonalProfileHistory) = PersonalProfileSyncHistory(
        profileId = history.profileId,
        versions = history.versions.map { version -> PersonalProfileSyncVersion(
            versionId = version.versionId,
            names = version.fields.names,
            classNames = version.fields.classNames,
            courseIds = version.fields.courseIds,
            groups = version.fields.groups,
            roles = version.fields.roles,
            effectiveFrom = version.effectiveFrom,
            effectiveUntil = version.effectiveUntil,
        ) },
        sourceVersions = history.sourceVersions.map { version -> PersonalSourceProfileSyncVersion(
            versionId = version.versionId,
            sourceId = version.sourceId,
            names = version.fields.names,
            classNames = version.fields.classNames,
            courseIds = version.fields.courseIds,
            groups = version.fields.groups,
            roles = version.fields.roles,
            direct = version.fields.direct,
            everyone = version.fields.everyone,
            effectiveFrom = version.effectiveFrom,
            effectiveUntil = version.effectiveUntil,
        ) },
    )

    private fun PersonalProfileSyncHistory.toLocal() = PersonalProfileHistory(
        profileId = profileId,
        versions = versions.map { version -> PersonalProfileVersion(
            versionId = version.versionId,
            fields = PersonalProfileFields(version.names, version.classNames, version.courseIds, version.groups, version.roles),
            effectiveFrom = version.effectiveFrom,
            effectiveUntil = version.effectiveUntil,
        ) },
        sourceVersions = sourceVersions.map { version -> PersonalSourceProfileVersion(
            versionId = version.versionId,
            sourceId = version.sourceId,
            fields = PersonalSourceProfileFields(version.names, version.classNames, version.courseIds,
                version.groups, version.roles, version.direct, version.everyone),
            effectiveFrom = version.effectiveFrom,
            effectiveUntil = version.effectiveUntil,
        ) },
    )

    private fun sha256Hex(value: String): String = java.security.MessageDigest.getInstance("SHA-256")
        .digest(value.toByteArray(Charsets.UTF_8)).take(20).joinToString("") { "%02x".format(it) }
}
