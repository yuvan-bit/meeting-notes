package com.meetingnotes.app.course

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.*
import org.junit.Test

class AcademicQrLoginTest {
    private val callback = "https://cas.hbc.edu.cn/cas/login".toHttpUrl().newBuilder()
        .addQueryParameter("service", "https://jwxt.hbc.edu.cn/sso/return?next=course&term=1")
        .addQueryParameter("client_name", "QyWeiXinClient").build()
    private val entry = "https://open.work.weixin.qq.com/wwopen/sso/qrConnect".toHttpUrl().newBuilder()
        .addQueryParameter("appid", "sample-app").addQueryParameter("agentid", "42")
        .addQueryParameter("state", "sample state + &")
        .addQueryParameter("redirect_uri", callback.toString()).build()
    private val settings = mapOf(
        "key" to "synthetic-key", "appid" to "sample-app", "state" to "sample state + &",
        "redirect_uri" to callback.toString(),
        "qrUrl" to "//open.work.weixin.qq.com/wwopen/sso/qrImg?key=synthetic-key",
        "business_type" to "sso", "longPollGetUrl" to "/wwopen/sso/l/qrConnect",
    )
    private fun page(values: Map<String, String> = settings, codeType: JsonPrimitive? = null) =
        "<html><script>window.settings = " + JsonObject(
            values.mapValues { JsonPrimitive(it.value) } +
                if (codeType == null) emptyMap() else mapOf("code_type" to codeType),
        ) + ";</script></html>"
    private fun session() = parseAcademicQrSettings(page(), entry.toString())
    private fun rejects(block: () -> Unit) {
        try { block(); fail("Expected rejection") } catch (_: IllegalArgumentException) { }
    }

    @Test fun usesSchoolGeneratedCallbackAndState() {
        val result = session()
        assertEquals(callback, result.redirect)
        assertEquals("sample state + &", result.state)
        assertEquals("synthetic-key", result.imageUrl.queryParameter("key"))
        assertTrue(academicQrEntryAllowed(entry.toString()))
    }

    @Test fun rejectsUnsafeEntriesAndDuplicateParameters() {
        for (url in listOf(
            entry.newBuilder().scheme("http").build(),
            entry.newBuilder().host("evil.example").build(),
            entry.newBuilder().username("user").build(),
            entry.newBuilder().port(444).build(),
            entry.newBuilder().encodedPath("/other").build(),
            entry.newBuilder().addQueryParameter("state", "second").build(),
            entry.newBuilder().setQueryParameter("redirect_uri", "https://evil.example/cas/login").build(),
            entry.newBuilder().setQueryParameter("redirect_uri", callback.newBuilder().addQueryParameter("code", "old").build().toString()).build(),
        )) assertFalse(url.encodedPath, academicQrEntryAllowed(url.toString()))
    }

    @Test fun rejectsChangedSettingsAndImageOrigins() {
        for ((key, value) in listOf(
            "redirect_uri" to callback.newBuilder().setQueryParameter("service", "changed").build().toString(),
            "appid" to "different", "state" to "different", "key" to "different",
            "business_type" to "native", "longPollGetUrl" to "https://evil.example/poll",
            "qrUrl" to "https://evil.example/wwopen/sso/qrImg?key=synthetic-key",
            "qrUrl" to "https://open.work.weixin.qq.com/other?key=synthetic-key",
        )) rejects { parseAcademicQrSettings(page(settings + (key to value)), entry.toString()) }
    }

    @Test fun handlesAllVerifiedPollStatuses() {
        val statuses = mapOf(
            "NEVER" to AcademicQrStatus.WAITING, "ING" to AcademicQrStatus.SCANNED,
            "FAIL" to AcademicQrStatus.CANCELED, "ERR" to AcademicQrStatus.EXPIRED,
        )
        for ((wire, expected) in statuses) {
            val result = parseAcademicQrPoll("jsonpCallback({\"status\":\"QRCODE_SCAN_$wire\"});", session())
            assertEquals(expected, result.status)
            assertNull(result.callbackUrl)
        }
    }

    @Test fun returnsEncodedAuthorizationToOriginalSchoolSession() {
        val raw = JsonObject(mapOf(
            "status" to JsonPrimitive("QRCODE_SCAN_SUCC"),
            "auth_code" to JsonPrimitive("synthetic+code&= value"),
        )).toString()
        val result = parseAcademicQrPoll(raw, session())
        val url = requireNotNull(result.callbackUrl).toHttpUrl()
        assertEquals(AcademicQrStatus.CONFIRMED, result.status)
        assertEquals(callback.queryParameter("service"), url.queryParameter("service"))
        assertEquals("QyWeiXinClient", url.queryParameter("client_name"))
        assertEquals("synthetic+code&= value", url.queryParameter("code"))
        assertEquals("sample state + &", url.queryParameter("state"))
    }

    @Test fun numericServiceCodeTypeUsesAuthCodeAndPreservesSchoolCallback() {
        for (codeType in listOf(JsonPrimitive(1), JsonPrimitive(1.0))) {
            val session = parseAcademicQrSettings(page(codeType = codeType), entry.toString())
            val result = parseAcademicQrPoll(
                "{\"status\":\"QRCODE_SCAN_SUCC\",\"auth_code\":\"synthetic+code&= value\"}",
                session,
            )
            val url = requireNotNull(result.callbackUrl).toHttpUrl()
            assertEquals(AcademicQrStatus.CONFIRMED, result.status)
            assertEquals("synthetic+code&= value", url.queryParameter("auth_code"))
            assertNull(url.queryParameter("code"))
            assertEquals(callback.queryParameter("service"), url.queryParameter("service"))
            assertEquals("QyWeiXinClient", url.queryParameter("client_name"))
            assertEquals("sample state + &", url.queryParameter("state"))
            assertEquals("sample-app", url.queryParameter("appid"))
        }
    }

    @Test fun otherCodeTypesKeepCodeWithoutJavascriptTypeCoercion() {
        for (codeType in listOf(null, JsonPrimitive(0), JsonPrimitive(2), JsonPrimitive("1"), JsonPrimitive(true))) {
            val session = parseAcademicQrSettings(page(codeType = codeType), entry.toString())
            val result = parseAcademicQrPoll(
                "{\"status\":\"QRCODE_SCAN_SUCC\",\"auth_code\":\"synthetic-code\"}",
                session,
            )
            val url = requireNotNull(result.callbackUrl).toHttpUrl()
            assertEquals("synthetic-code", url.queryParameter("code"))
            assertNull(url.queryParameter("auth_code"))
        }
    }

    @Test fun serviceCodeTypeStillRejectsChangedCallbackAndState() {
        rejects {
            parseAcademicQrSettings(page(settings + ("state" to "changed"), JsonPrimitive(1)), entry.toString())
        }
        val session = parseAcademicQrSettings(page(codeType = JsonPrimitive(1)), entry.toString())
        rejects {
            parseAcademicQrPoll(
                "{\"status\":\"QRCODE_SCAN_SUCC\",\"auth_code\":\"synthetic-code\",\"redirect_uri\":\"https://evil.example/\"}",
                session,
            )
        }
    }

    @Test fun refusesRedirectSubstitutionUnknownStatusAndMissingCode() {
        rejects { parseAcademicQrPoll("{\"status\":\"QRCODE_SCAN_SUCC\",\"auth_code\":\"fake\",\"redirect_uri\":\"https://evil.example/\"}", session()) }
        rejects { parseAcademicQrPoll("{\"status\":\"QRCODE_SCAN_SUCC\"}", session()) }
        rejects { parseAcademicQrPoll("{\"status\":\"OTHER\"}", session()) }
    }

    @Test fun rejectsMalformedExecutableAndOversizedResponses() {
        rejects { parseAcademicQrSettings("<script>window.settings = alert(1);</script>", entry.toString()) }
        rejects { parseAcademicQrSettings("x".repeat(256 * 1024 + 1), entry.toString()) }
        rejects { parseAcademicQrPoll("x".repeat(16 * 1024 + 1), session()) }
        rejects { parseAcademicQrPoll("jsonpCallback({\"status\":\"QRCODE_SCAN_NEVER\"});alert(1)", session()) }
    }
}
