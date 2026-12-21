package com.meetingnotes.app.data

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RegistrationVerificationApiTest {
    private val server = "https://server.example"

    @Test
    fun verificationAndRegisterRequestsUseNewContract() = runBlocking {
        val requests = mutableListOf<Pair<String, String>>()
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            val body = Buffer().also { request.body?.writeTo(it) }.readUtf8()
            requests += request.url.encodedPath to body
            val responseBody = if (request.url.encodedPath.endsWith("/register")) {
                """{"user":{"id":"9001","email":"member@example.com"},"token":"synthetic-session","expires_at":"2027-01-01T00:00:00Z"}"""
            } else """{"message":"If the invitation is valid, check your email."}"""
            Response.Builder()
                .request(request)
                .protocol(Protocol.HTTP_1_1)
                .code(if (request.url.encodedPath.endsWith("registration-codes")) 202 else 200)
                .message("Synthetic")
                .body(responseBody.toResponseBody())
                .build()
        }.build()
        val api = ApiClient(
            SettingsStore(MemoryPreferences(), encryptToken = { it }, decryptToken = { it }),
            client,
        )

        api.requestRegistrationCode(server, " invitation-123456 ", " Member@Example.com ")
        val session = api.registerAccount(
            server, "invitation-123456", "Member@Example.com", "synthetic-password-123",
            "042681", "Member",
        )

        assertEquals("9001", session.user.id)
        assertEquals("/api/v1/accounts/registration-codes", requests[0].first)
        val verificationPayload = Json.parseToJsonElement(requests[0].second).jsonObject
        assertEquals("invitation-123456", verificationPayload["invite_code"]?.jsonPrimitive?.content)
        assertEquals("member@example.com", verificationPayload["email"]?.jsonPrimitive?.content)
        assertEquals("/api/v1/accounts/register", requests[1].first)
        val registrationPayload = Json.parseToJsonElement(requests[1].second).jsonObject
        assertEquals("042681", registrationPayload["verification_code"]?.jsonPrimitive?.content)
        assertEquals("member@example.com", registrationPayload["email"]?.jsonPrimitive?.content)
        assertTrue("Password remains in the registration request body", "synthetic-password-123" in requests[1].second)
    }

    @Test
    fun registrationMail503IsExplainedClearly() = runBlocking {
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            Response.Builder()
                .request(chain.request())
                .protocol(Protocol.HTTP_1_1)
                .code(503)
                .message("Unavailable")
                .body("{}".toResponseBody())
                .build()
        }.build()
        val api = ApiClient(
            SettingsStore(MemoryPreferences(), encryptToken = { it }, decryptToken = { it }),
            client,
        )

        try {
            api.requestRegistrationCode(server, "invitation-123456", "member@example.com")
            throw AssertionError("Expected an unavailable email service error")
        } catch (error: ApiException) {
            assertEquals(503, error.statusCode)
            assertEquals("注册邮件服务尚未就绪，请稍后再试", error.message)
        }
    }
}
