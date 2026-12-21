package com.meetingnotes.app.data

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList

class SemesterPublicationTransportTest {
    private fun obj(value: String) = Json.parseToJsonElement(value) as JsonObject
    private val semester = obj("""{"title":"合成学期","monday":"2026-12-14","weeks":16,"timezone":"Asia/Shanghai"}""")
    private val course = SemesterPublicationObject("synthetic-course", obj("""{"semester_id":"synthetic-term","title":"合成课程"}"""))
    private val lesson = SemesterPublicationObject("synthetic-lesson", obj("""{"semester_id":"synthetic-term","course_id":"synthetic-course","date":"2026-12-17","week":1,"period_start":3,"period_end":4}"""))
    private fun operation() = SemesterPublicationOperation("synthetic-op", 0L, semester = semester, courses = listOf(course), lessons = listOf(lesson))
    private fun snapshot(revision: Long = 1L) = SemesterPublicationSnapshot(
        SEMESTER_PUBLICATION_NAMESPACE, false, "synthetic-term", revision, operationId = "synthetic-op", etag = "a".repeat(64),
        semester = semester, courses = listOf(course), lessons = listOf(lesson),
        manifest = SemesterPublicationManifest("publication", listOf(
            SemesterPublicationMember("semester", "synthetic-term", revision),
            SemesterPublicationMember("course", "synthetic-course", revision),
            SemesterPublicationMember("lesson", "synthetic-lesson", revision),
        ), 1, 1),
    )
    private fun header() = SemesterPublicationHeader("synthetic-term", 1L, "合成学期", courseCount = 1, lessonCount = 1)

    private inner class Harness {
        private val server = "https://synthetic.invalid/base"
        private val captured = PersonalSyncSession(server, "9001", LocalDataScope.key(server, "9001"), "synthetic-token", "synthetic-device")
        @Volatile var current: PersonalSyncSession? = captured
        val requests = CopyOnWriteArrayList<Request>()
        var reply: (Request) -> Pair<Int, String> = { 200 to Json.encodeToString(SemesterPublicationReceipt(true, snapshot())) }
        val session = CapturedPersonalSyncTransport(captured, { current }, OkHttpClient.Builder().addInterceptor { chain ->
            requests += chain.request()
            val (code, text) = reply(chain.request())
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(code).message("Synthetic")
                .body(text.toResponseBody()).build()
        }.build())
        val transport = CapturedSemesterPublicationTransport(session)
    }

    @Test fun publishUsesDedicatedNamespacePathAndRetainsCapturedAuthorization() {
        runBlocking {
            val h = Harness()
            val result = h.transport.publish("synthetic-term", operation())
            assertEquals(SEMESTER_PUBLICATION_NAMESPACE, result.snapshot.namespace)
            val request = h.requests.single()
            assertEquals("/base/api/v1/personal-semesters/synthetic-term/publications", request.url.encodedPath)
            assertEquals("POST", request.method)
            assertEquals("Bearer synthetic-token", request.header("Authorization"))
            val buffer = Buffer()
            request.body!!.writeTo(buffer)
            val wire = obj(buffer.readUtf8())
            assertTrue(wire.containsKey("expected_revision"))
            assertFalse(wire.containsKey("owner"))
            assertFalse(wire.containsKey("token"))
            assertEquals(h.session.ownerScope, h.transport.ownerScope)
        }
    }

    @Test fun immutableAndLatestReadsCheckSemesterAndPublicationRevision() {
        runBlocking {
            val h = Harness()
            h.reply = { 200 to Json.encodeToString(snapshot(2L)) }
            assertEquals(2L, h.transport.latest("synthetic-term").revision)
            assertEquals("/base/api/v1/personal-semesters/synthetic-term", h.requests.last().url.encodedPath)
            assertEquals(2L, h.transport.get("synthetic-term", 2L).revision)
            assertTrue(h.requests.last().url.encodedPath.endsWith("/publications/2"))
            failure<SemesterPublicationValidationException> { h.transport.get("synthetic-term", 1L) }
            failure<SemesterPublicationValidationException> { h.transport.latest("other-term") }
        }
    }

    @Test fun sharedHelperRejectsPathsOutsideTheFixedPublicationRoutes() {
        runBlocking {
            val h = Harness()
            failure<PersonalSyncValidationException> { h.session.publicationRequest("POST", listOf("other-resource"), body = "{}") }
            failure<PersonalSyncValidationException> { h.session.publicationRequest("GET", listOf("synthetic-term", "publications")) }
            failure<PersonalSyncValidationException> { h.session.publicationRequest("GET", listOf("synthetic-term", "publications", "0")) }
            failure<PersonalSyncValidationException> { h.session.publicationRequest("GET", listOf("synthetic-term"), query = mapOf("cursor" to "opaque")) }
            failure<PersonalSyncValidationException> { h.session.publicationRequest("DELETE", listOf("synthetic-term")) }
            assertTrue(h.requests.isEmpty())
        }
    }

    @Test fun conflictKeepsHeaderInPublicationRevisionScopeWithoutPersonalSyncConversion() {
        runBlocking {
            val h = Harness()
            h.reply = { 409 to Json.encodeToString(SemesterPublicationConflict("revision_conflict", header(), 1L)) }
            val error = failure<SemesterPublicationConflictException> { h.transport.publish("synthetic-term", operation()) }
            assertEquals("synthetic-term", error.conflict.current?.semesterId)
            assertEquals(1L, error.conflict.serverRevision)
            h.reply = { 409 to Json.encodeToString(SemesterPublicationConflict("operation_id_reused")) }
            assertEquals("operation_id_reused", failure<SemesterPublicationConflictException> { h.transport.publish("synthetic-term", operation()) }.conflict.error)
            h.reply = { 409 to Json.encodeToString(SemesterPublicationConflict("revision_conflict", header().copy(semesterId = "other-term"), 1L)) }
            failure<SemesterPublicationValidationException> { h.transport.publish("synthetic-term", operation()) }
        }
    }

    @Test fun fixedRoundHeaderListKeepsOpaqueCursorWithoutCheckpoint() {
        runBlocking {
            val h = Harness()
            h.reply = { 200 to Json.encodeToString(SemesterPublicationPage(listOf(header()), "next-opaque", false)) }
            val first = h.transport.list("opaque+cursor/=?", 1)
            assertFalse(first.complete)
            assertEquals("opaque+cursor/=?", h.requests.single().url.queryParameter("cursor"))
            assertEquals("1", h.requests.single().url.queryParameter("limit"))
            assertEquals("/base/api/v1/personal-semesters", h.requests.single().url.encodedPath)
            h.reply = { 200 to Json.encodeToString(SemesterPublicationPage(emptyList(), null, true)) }
            assertTrue(h.transport.list().complete)
        }
    }

    @Test fun responseCannotAcknowledgeAnotherOperationOrAnOldPublication() {
        runBlocking {
            val h = Harness()
            h.reply = { 200 to Json.encodeToString(SemesterPublicationReceipt(true, snapshot().copy(operationId = "other-operation"))) }
            failure<SemesterPublicationValidationException> { h.transport.publish("synthetic-term", operation()) }
            h.reply = { 200 to Json.encodeToString(SemesterPublicationReceipt(true, snapshot())) }
            failure<SemesterPublicationValidationException> { h.transport.publish("synthetic-term", operation().copy(expectedRevision = 1L)) }
            h.reply = { 200 to Json.encodeToString(SemesterPublicationReceipt(true, snapshot(2L))) }
            failure<SemesterPublicationValidationException> { h.transport.publish("synthetic-term", operation()) }
            // A durable old receipt remains valid for its unchanged original base.
            h.reply = { 200 to Json.encodeToString(SemesterPublicationReceipt(true, snapshot())) }
            assertEquals(1L, h.transport.publish("synthetic-term", operation()).snapshot.revision)
        }
    }

    @Test fun sessionChangeDropsPublicationResponseAndRejectsGuardedCommit() {
        runBlocking {
            val h = Harness()
            h.reply = { h.current = null; 200 to Json.encodeToString(SemesterPublicationReceipt(true, snapshot())) }
            failure<PersonalSyncSessionChangedException> { h.transport.publish("synthetic-term", operation()) }
            var committed = false
            failure<PersonalSyncSessionChangedException> { h.transport.withCurrentSession { committed = true } }
            assertFalse(committed)
            failure<PersonalSyncSessionChangedException> { h.transport.latest("synthetic-term") }
            assertEquals(1, h.requests.size)
        }
    }

    @Test fun successCannotAcknowledgeADifferentCompleteGraphWithTheSameOperationAndRevision() {
        runBlocking {
            val h = Harness()
            val empty = snapshot().copy(courses = emptyList(), lessons = emptyList(),
                manifest = SemesterPublicationManifest("publication",
                    listOf(SemesterPublicationMember("semester", "synthetic-term", 1L)), 0, 0))
            empty.validate()
            h.reply = { 200 to Json.encodeToString(SemesterPublicationReceipt(true, empty)) }
            failure<SemesterPublicationValidationException> { h.transport.publish("synthetic-term", operation()) }
            assertEquals(1, h.requests.size)
        }
    }

    @Test fun successCannotChangeContentWhileKeepingEveryMemberIdentity() {
        runBlocking {
            val h = Harness()
            val changed = listOf(
                snapshot().copy(semester = obj(semester.toString().replace("合成学期", "错误学期"))),
                snapshot().copy(courses = listOf(course.copy(data = obj(course.data.toString().replace("合成课程", "另一课程"))))),
                snapshot().copy(lessons = listOf(lesson.copy(data = obj(lesson.data.toString().replace("\"period_end\":4", "\"period_end\":5"))))),
            )
            for (value in changed) {
                value.validate()
                h.reply = { 200 to Json.encodeToString(SemesterPublicationReceipt(true, value)) }
                failure<SemesterPublicationValidationException> { h.transport.publish("synthetic-term", operation()) }
            }
            assertEquals(3, h.requests.size)
        }
    }

    @Test fun overlargeRequestsAndResponsesFailWithoutTruncationOrSendingRequest() {
        runBlocking {
            val h = Harness()
            val longLocation = "合".repeat(200)
            val bigLessons = List(5_000) { index ->
                SemesterPublicationObject("lesson-$index", obj("""{"semester_id":"synthetic-term","course_id":"synthetic-course","date":"2026-12-17","week":1,"period_start":3,"period_end":4,"location":"$longLocation"}"""))
            }
            failure<SemesterPublicationValidationException> { h.transport.publish("synthetic-term", operation().copy(lessons = bigLessons)) }
            assertTrue(h.requests.isEmpty())
            h.reply = { 200 to " ".repeat(4 * 1024 * 1024 + 1) }
            assertEquals(502, failure<PersonalSyncTransportException> { h.transport.latest("synthetic-term") }.statusCode)
        }
    }

    @Test fun malformedConflictAndRedirectUseSafeFixedErrorsAndDoNotResend() {
        runBlocking {
            for (code in listOf(307, 401, 404, 409, 422, 503)) {
                val h = Harness()
                h.reply = { code to """{"detail":"synthetic-private-response"}""" }
                val result = failure<PersonalSyncTransportException> { h.transport.publish("synthetic-term", operation()) }
                assertEquals(code, result.statusCode)
                assertFalse(result.toString().contains("synthetic-private-response"))
                assertEquals(1, h.requests.size)
            }
        }
    }

    private suspend inline fun <reified T : Throwable> failure(block: suspend () -> Unit): T {
        try { block() } catch (e: Throwable) {
            if (e is T) return e
            throw e
        }
        throw AssertionError("Expected ${T::class.java.simpleName}")
    }
}
