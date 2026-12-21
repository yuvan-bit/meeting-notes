package com.meetingnotes.app.personal

import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneOffset
import kotlinx.serialization.Serializable

/** Local confirmed history, independent of the personal-sync and semester-publication queues. */
@Serializable
internal data class PersonalProfileHistory(
    val profileId: String,
    val versions: List<PersonalProfileVersion>,
    val sourceVersions: List<PersonalSourceProfileVersion> = emptyList(),
)

@Serializable
internal data class PersonalProfileFields(
    val names: List<String> = emptyList(),
    val classNames: List<String> = emptyList(),
    /** References belong to personal-sync courses, never semester-publication course IDs. */
    val courseIds: List<String> = emptyList(),
    val groups: List<String> = emptyList(),
    val roles: List<String> = emptyList(),
)

@Serializable
internal data class PersonalProfileVersion(
    val versionId: String,
    val fields: PersonalProfileFields,
    /** Explicit UTC, start inclusive and end exclusive; null is unbounded. */
    val effectiveFrom: String? = null,
    val effectiveUntil: String? = null,
)

/** Each nullable list inherits the selected global version; an empty list explicitly clears it. */
@Serializable
internal data class PersonalSourceProfileFields(
    val names: List<String>? = null,
    val classNames: List<String>? = null,
    val courseIds: List<String>? = null,
    val groups: List<String>? = null,
    val roles: List<String>? = null,
    /** These are source-only choices. Null resolves to false, never to an enabled default. */
    val direct: Boolean? = null,
    val everyone: Boolean? = null,
)

@Serializable
internal data class PersonalSourceProfileVersion(
    val versionId: String,
    /** Must be an explicitly selected, existing server source ID. No app/title/hash matching. */
    val sourceId: String,
    val fields: PersonalSourceProfileFields,
    val effectiveFrom: String? = null,
    val effectiveUntil: String? = null,
)

internal object PersonalProfileValidation {
    const val MAX_VERSIONS = 2000
    private val stableId = Regex("[A-Za-z0-9][A-Za-z0-9._:-]{0,99}")

    fun requireHistory(history: PersonalProfileHistory) {
        requireId(history.profileId)
        require(history.versions.size + history.sourceVersions.size <= MAX_VERSIONS) { "档案历史超过本机支持范围" }
        val versionIds = history.versions.map { it.versionId } + history.sourceVersions.map { it.versionId }
        require(versionIds.toSet().size == versionIds.size) { "档案版本 ID 重复" }
        versionIds.forEach(::requireId)
        history.versions.forEach { version ->
            requireFields(version.fields)
            requireRange(version.effectiveFrom, version.effectiveUntil)
        }
        history.sourceVersions.forEach { version ->
            requireSourceId(version.sourceId)
            val fields = version.fields
            fields.names?.let { requireLabels(it, 20) }
            fields.classNames?.let { requireLabels(it, 30) }
            fields.courseIds?.let(::requireCourseIds)
            fields.groups?.let { requireLabels(it, 50) }
            fields.roles?.let { requireLabels(it, 30) }
            require(fields.direct != true || fields.everyone != true) { "私聊与全员来源标记不能同时启用" }
            requireRange(version.effectiveFrom, version.effectiveUntil)
        }
    }

    fun requireFields(fields: PersonalProfileFields) {
        requireLabels(fields.names, 20)
        requireLabels(fields.classNames, 30)
        requireCourseIds(fields.courseIds)
        requireLabels(fields.groups, 50)
        requireLabels(fields.roles, 30)
    }

    fun requireSourceId(id: String) {
        requireId(id)
        require(!id.startsWith("local_", ignoreCase = true)) { "来源覆盖须明确关联已有服务器来源，不能使用本机临时来源" }
    }

    fun requireProfileId(id: String) = requireId(id)

    private fun requireId(id: String) {
        require(stableId.matches(id)) { "档案稳定 ID 格式无效" }
    }

    private fun requireLabels(values: List<String>, max: Int) {
        require(values.size <= max && values.toSet().size == values.size) { "档案字段数量超限或重复" }
        require(values.all { value ->
            value.isNotBlank() && value == value.trim() && value.codePointCount(0, value.length) <= 100 &&
                value.none { it.isISOControl() } && hasValidUnicode(value)
        }) { "档案文字须为 1 至 100 个字符，且不能包含首尾空白或控制字符" }
    }

    private fun requireCourseIds(values: List<String>) {
        require(values.size <= 100 && values.toSet().size == values.size) { "档案课程引用数量超限或重复" }
        values.forEach(::requireId)
    }

    private fun requireRange(from: String?, until: String?) {
        val start = from?.let(::parseUtc)
        val end = until?.let(::parseUtc)
        require(start == null || end == null || start < end) { "档案有效期结束须晚于开始" }
    }

    internal fun parseUtc(value: String): Instant {
        require(value.length <= 40 && (value.endsWith("Z") || value.endsWith("+00:00"))) { "档案有效期须明确使用 UTC" }
        val parsed = try { OffsetDateTime.parse(value) } catch (_: RuntimeException) {
            throw IllegalArgumentException("档案有效期格式无效")
        }
        require(parsed.offset == ZoneOffset.UTC && parsed.year in 1..9999) { "档案有效期格式无效" }
        return parsed.toInstant()
    }

    internal fun hasValidUnicode(value: String): Boolean {
        var index = 0
        while (index < value.length) {
            val char = value[index]
            if (char.isHighSurrogate()) {
                if (index + 1 >= value.length || !value[index + 1].isLowSurrogate()) return false
                index += 2
            } else {
                if (char.isLowSurrogate()) return false
                index++
            }
        }
        return true
    }
}
