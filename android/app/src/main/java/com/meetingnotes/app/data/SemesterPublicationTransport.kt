package com.meetingnotes.app.data

import kotlinx.serialization.SerializationException
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import java.io.IOException

interface SemesterPublicationTransport {
    val ownerScope: String
    fun requireCurrentSession()
    fun <T> withCurrentSession(block: () -> T): T
    suspend fun publish(semesterId: String, operation: SemesterPublicationOperation): SemesterPublicationReceipt
    suspend fun latest(semesterId: String): SemesterPublicationSnapshot
    suspend fun get(semesterId: String, revision: Long): SemesterPublicationSnapshot
    suspend fun list(cursor: String? = null, limit: Int = 100): SemesterPublicationPage
}

class SemesterPublicationConflictException(val conflict: SemesterPublicationConflict) :
    IOException("整学期发布发生冲突，请保留本机课表并核对服务器版本")

/** No snapshot is converted into personal_objects or attached to profile course IDs. */
internal class CapturedSemesterPublicationTransport(
    private val session: CapturedPersonalSyncTransport,
) : SemesterPublicationTransport {
    override val ownerScope: String get() = session.ownerScope
    private val json = Json { ignoreUnknownKeys = true; explicitNulls = false; encodeDefaults = true }
    override fun requireCurrentSession() = session.requireCurrentSession()
    override fun <T> withCurrentSession(block: () -> T): T = session.withCurrentSession(block)

    override suspend fun publish(semesterId: String, operation: SemesterPublicationOperation): SemesterPublicationReceipt {
        operation.validate(semesterId)
        val body = json.encodeToString(operation)
        semesterPublicationRequire(body.toByteArray(Charsets.UTF_8).size <= SEMESTER_PUBLICATION_MAX_REQUEST_BYTES)
        val raw = session.publicationRequest("POST", listOf(semesterId, "publications"), body = body)
        if (raw.first == 409) {
            val conflict = decodeConflict(raw.second)
            conflict.current?.let { semesterPublicationRequire(it.semesterId == semesterId) }
            requireCurrentSession()
            throw SemesterPublicationConflictException(conflict)
        }
        ensureSuccess(raw.first)
        val receipt = decode<SemesterPublicationReceipt>(raw.second)
        validateSemesterPublicationReceiptFor(semesterId, operation, receipt)
        requireCurrentSession()
        return receipt
    }

    override suspend fun latest(semesterId: String): SemesterPublicationSnapshot {
        validateSemesterPublicationId(semesterId)
        val raw = session.publicationRequest("GET", listOf(semesterId))
        ensureSuccess(raw.first)
        val snapshot = decode<SemesterPublicationSnapshot>(raw.second).validate()
        semesterPublicationRequire(snapshot.semesterId == semesterId)
        requireCurrentSession()
        return snapshot
    }

    override suspend fun get(semesterId: String, revision: Long): SemesterPublicationSnapshot {
        validateSemesterPublicationId(semesterId)
        semesterPublicationRequire(revision in 1L..PERSONAL_SYNC_MAX_REVISION)
        val raw = session.publicationRequest("GET", listOf(semesterId, "publications", revision.toString()))
        ensureSuccess(raw.first)
        val snapshot = decode<SemesterPublicationSnapshot>(raw.second).validate()
        semesterPublicationRequire(snapshot.semesterId == semesterId && snapshot.revision == revision)
        requireCurrentSession()
        return snapshot
    }

    override suspend fun list(cursor: String?, limit: Int): SemesterPublicationPage {
        semesterPublicationRequire(limit in 1..100 && (cursor == null || cursor.isNotBlank() && cursor.length <= 1024))
        val query = mutableMapOf("limit" to limit.toString())
        cursor?.let { query["cursor"] = it }
        val raw = session.publicationRequest("GET", query = query)
        // A future structured list conflict may omit a term; preserve its safe code.
        if (raw.first == 409) {
            val conflict = decodeConflict(raw.second)
            semesterPublicationRequire(conflict.current == null)
            requireCurrentSession()
            throw SemesterPublicationConflictException(conflict)
        }
        ensureSuccess(raw.first)
        val page = decode<SemesterPublicationPage>(raw.second).validate()
        semesterPublicationRequire(page.items.size <= limit)
        requireCurrentSession()
        return page
    }

    private fun ensureSuccess(code: Int) {
        if (code !in 200..299) throw PersonalSyncTransportException(code)
    }

    private inline fun <reified T> decode(value: String): T = try {
        json.decodeFromString<T>(value)
    } catch (_: SerializationException) {
        throw PersonalSyncTransportException(502)
    }

    private fun decodeConflict(value: String): SemesterPublicationConflict = try {
        val root = json.parseToJsonElement(value) as? JsonObject ?: throw PersonalSyncTransportException(409)
        val data = root["detail"] as? JsonObject ?: root
        json.decodeFromString<SemesterPublicationConflict>(data.toString()).validate()
    } catch (_: SerializationException) {
        throw PersonalSyncTransportException(409)
    } catch (_: SemesterPublicationValidationException) {
        throw PersonalSyncTransportException(409)
    }
}
