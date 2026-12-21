package com.meetingnotes.app.personal

import java.security.MessageDigest
import java.time.Instant

internal enum class PersonalProfileMergeChoice { LOCAL, REMOTE }

internal data class PersonalProfileMergeConflict(
    val id: String,
    /** `global` or `source:<stable source id>` labels affected by this conflict. */
    val scopes: List<String>,
    val localVersionIds: List<String>,
    val remoteVersionIds: List<String>,
)

/** Immutable input snapshot for a full-history merge preview. */
internal data class PersonalProfileMergePreview(
    val canonicalProfileId: String,
    val localHistory: PersonalProfileHistory?,
    val remoteHistory: PersonalProfileHistory?,
    val conflicts: List<PersonalProfileMergeConflict>,
    internal val mergeRecords: List<PersonalProfileMergeRecord>,
)

internal data class PersonalProfileMergeResult(
    /** Null means at least one conflict still needs an explicit choice, or both sides are empty. */
    val history: PersonalProfileHistory?,
    val unresolvedConflictIds: List<String>,
)

/**
 * Account-stable and server-stable identifier for the single global profile object.
 * The owner scope is already the normalized server URL plus authenticated account ID. Hashing
 * keeps those values out of the object ID while giving every installation the same identity.
 */
internal fun canonicalPersonalProfileId(ownerScope: String, existingServerProfileId: String? = null): String {
    require(ownerScope.isNotBlank() && PersonalProfileValidation.hasValidUnicode(ownerScope)) {
        "档案同步归属无效"
    }
    existingServerProfileId?.let(PersonalProfileValidation::requireProfileId)
    if (existingServerProfileId != null) return existingServerProfileId
    val digest = MessageDigest.getInstance("SHA-256").digest(ownerScope.toByteArray(Charsets.UTF_8))
    return "profile_" + digest.take(20).joinToString("") { "%02x".format(it) }
}

/**
 * Compares complete histories and prepares a loss-preserving union. Distinct, disjoint history
 * entries can be merged directly. Entries with overlapping coverage or a reused version ID are
 * grouped into conflicts, and the caller must choose which complete side of each group to keep.
 * The function performs no I/O and never changes either input.
 */
internal fun previewPersonalProfileMerge(
    local: PersonalProfileHistory?,
    remote: PersonalProfileHistory?,
    ownerScope: String,
    existingServerProfileId: String? = null,
): PersonalProfileMergePreview {
    local?.let(PersonalProfileValidation::requireHistory)
    remote?.let(PersonalProfileValidation::requireHistory)
    val canonicalId = canonicalPersonalProfileId(ownerScope, existingServerProfileId)
    require(remote == null || existingServerProfileId == null || remote.profileId == existingServerProfileId) {
        "服务器档案 ID 与完整历史不一致"
    }
    val canonicalLocal = local?.copy(profileId = canonicalId)
    val canonicalRemote = remote?.copy(profileId = canonicalId)
    val records = mutableListOf<PersonalProfileMergeRecord>()
    canonicalLocal?.let { history -> records += history.records(isLocal = true) }
    canonicalRemote?.let { history -> records += history.records(isLocal = false) }

    val unique = mutableListOf<PersonalProfileMergeRecord>()
    for (record in records) {
        val same = unique.indexOfFirst { it.sameVersion(record) }
        if (same < 0) unique += record
        else unique[same] = unique[same].copy(
            isLocal = unique[same].isLocal || record.isLocal,
            isRemote = unique[same].isRemote || record.isRemote,
        )
    }

    val components = conflictComponents(unique)
    val conflicts = components.filter { component ->
        if (component.size < 2) return@filter false
        component.map { it.versionSignature() }.toSet().let { signatures ->
            val localSignatures = component.filter { it.isLocal }.map { it.versionSignature() }.toSet()
            val remoteSignatures = component.filter { it.isRemote }.map { it.versionSignature() }.toSet()
            localSignatures != remoteSignatures && signatures.isNotEmpty()
        }
    }.mapIndexed { index, component ->
        PersonalProfileMergeConflict(
            id = "conflict-$index",
            scopes = component.map { it.scope }.distinct().sorted(),
            localVersionIds = component.filter { it.isLocal }.map { it.versionId }.distinct().sorted(),
            remoteVersionIds = component.filter { it.isRemote }.map { it.versionId }.distinct().sorted(),
        )
    }
    return PersonalProfileMergePreview(
        canonicalProfileId = canonicalId,
        localHistory = canonicalLocal,
        remoteHistory = canonicalRemote,
        conflicts = conflicts,
        mergeRecords = unique,
    )
}

/** Applies explicit per-conflict choices and returns a complete, validated candidate history. */
internal fun resolvePersonalProfileMerge(
    preview: PersonalProfileMergePreview,
    choices: Map<String, PersonalProfileMergeChoice>,
): PersonalProfileMergeResult {
    require(choices.keys.all { key -> preview.conflicts.any { it.id == key } }) {
        "档案合并预览已变化，请重新核对"
    }
    val unresolved = preview.conflicts.filter { it.id !in choices }.map { it.id }
    if (unresolved.isNotEmpty()) return PersonalProfileMergeResult(null, unresolved)
    if (preview.localHistory == null && preview.remoteHistory == null) {
        return PersonalProfileMergeResult(null, emptyList())
    }

    val choiceByVersion = mutableMapOf<String, PersonalProfileMergeChoice>()
    preview.conflicts.forEach { conflict ->
        val choice = choices.getValue(conflict.id)
        (conflict.localVersionIds + conflict.remoteVersionIds).forEach { versionId ->
            val previous = choiceByVersion.put(versionId, choice)
            require(previous == null || previous == choice) { "档案冲突分组不一致，请重新生成预览" }
        }
    }
    val chosen = preview.mergeRecords.filter { record ->
        when (choiceByVersion[record.versionId]) {
            PersonalProfileMergeChoice.LOCAL -> record.isLocal
            PersonalProfileMergeChoice.REMOTE -> record.isRemote
            null -> true
        }
    }
    val history = PersonalProfileHistory(
        profileId = preview.canonicalProfileId,
        versions = chosen.mapNotNull { (it.payload as? PersonalProfileMergePayload.Global)?.version }
            .sortedWith(versionOrder()),
        sourceVersions = chosen.mapNotNull { (it.payload as? PersonalProfileMergePayload.Source)?.version }
            .sortedWith(sourceVersionOrder()),
    )
    PersonalProfileValidation.requireHistory(history)
    return PersonalProfileMergeResult(history, emptyList())
}

internal sealed interface PersonalProfileMergePayload {
    data class Global(val version: PersonalProfileVersion) : PersonalProfileMergePayload
    data class Source(val version: PersonalSourceProfileVersion) : PersonalProfileMergePayload
}

internal data class PersonalProfileMergeRecord(
    val scope: String,
    val versionId: String,
    val effectiveFrom: String?,
    val effectiveUntil: String?,
    internal val payload: PersonalProfileMergePayload,
    val isLocal: Boolean,
    val isRemote: Boolean,
) {
    fun versionSignature(): String = "$scope\u0000$versionId\u0000$payload"
    fun sameVersion(other: PersonalProfileMergeRecord): Boolean =
        scope == other.scope && versionId == other.versionId && payload == other.payload
}

private fun PersonalProfileHistory.records(isLocal: Boolean): List<PersonalProfileMergeRecord> =
    versions.map { version -> PersonalProfileMergeRecord(
        scope = "global", versionId = version.versionId,
        effectiveFrom = version.effectiveFrom, effectiveUntil = version.effectiveUntil,
        payload = PersonalProfileMergePayload.Global(version), isLocal = isLocal, isRemote = !isLocal,
    ) } + sourceVersions.map { version -> PersonalProfileMergeRecord(
        scope = "source:${version.sourceId}", versionId = version.versionId,
        effectiveFrom = version.effectiveFrom, effectiveUntil = version.effectiveUntil,
        payload = PersonalProfileMergePayload.Source(version), isLocal = isLocal, isRemote = !isLocal,
    ) }

private fun conflictComponents(records: List<PersonalProfileMergeRecord>): List<List<PersonalProfileMergeRecord>> {
    val parent = IntArray(records.size) { it }
    fun root(index: Int): Int {
        var cursor = index
        while (parent[cursor] != cursor) {
            parent[cursor] = parent[parent[cursor]]
            cursor = parent[cursor]
        }
        return cursor
    }
    fun join(left: Int, right: Int) {
        val leftRoot = root(left)
        val rightRoot = root(right)
        if (leftRoot != rightRoot) parent[rightRoot] = leftRoot
    }
    for (left in records.indices) for (right in left + 1 until records.size) {
        val a = records[left]
        val b = records[right]
        val reusedIdWithDifferentContent = a.versionId == b.versionId && a.payload != b.payload
        if (reusedIdWithDifferentContent || (a.scope == b.scope && overlaps(a, b))) join(left, right)
    }
    return records.indices.groupBy(::root).values.map { indices ->
        indices.map(records::get).sortedWith(recordOrder())
    }.sortedBy { component -> component.joinToString("|") { it.scope + ":" + it.versionId } }
}

private fun overlaps(left: PersonalProfileMergeRecord, right: PersonalProfileMergeRecord): Boolean {
    val leftStart = left.effectiveFrom?.let(PersonalProfileValidation::parseUtc)
    val leftEnd = left.effectiveUntil?.let(PersonalProfileValidation::parseUtc)
    val rightStart = right.effectiveFrom?.let(PersonalProfileValidation::parseUtc)
    val rightEnd = right.effectiveUntil?.let(PersonalProfileValidation::parseUtc)
    return (leftEnd == null || rightStart == null || rightStart < leftEnd) &&
        (rightEnd == null || leftStart == null || leftStart < rightEnd)
}

private fun recordOrder(): Comparator<PersonalProfileMergeRecord> =
    compareBy<PersonalProfileMergeRecord>({ it.scope }, { it.effectiveFrom?.let(PersonalProfileValidation::parseUtc) ?: Instant.MIN }, { it.versionId })

private fun versionOrder(): Comparator<PersonalProfileVersion> =
    compareBy<PersonalProfileVersion>({ it.effectiveFrom?.let(PersonalProfileValidation::parseUtc) ?: Instant.MIN }, { it.versionId })

private fun sourceVersionOrder(): Comparator<PersonalSourceProfileVersion> =
    compareBy<PersonalSourceProfileVersion>({ it.sourceId }, { it.effectiveFrom?.let(PersonalProfileValidation::parseUtc) ?: Instant.MIN }, { it.versionId })
