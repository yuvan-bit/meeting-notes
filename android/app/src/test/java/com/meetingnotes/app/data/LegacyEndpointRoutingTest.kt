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
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import java.io.IOException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLException

/** Interceptors terminate every synthetic request before DNS or network I/O. */
class LegacyEndpointRoutingTest {
    private val legacy = "https://meeting-server.taile31a22.ts.net"
    private val publicEndpoint = "https://lingxuapp.asia/meeting"
    private val prefs = MemoryPreferences()
    private val settings = restartSettings()
    private val requests = mutableListOf<Request>()

    @Before fun productionRoutingIsSelectedAndExistingPairingIsRetained() {
        assumeTrue("Requires the production publicBaseUrl build property", NetworkPolicy.configuredServerUrl == publicEndpoint)
        settings.savePairing(legacy, "synthetic-token", "synthetic-device", "Synthetic", userId = "9001")
    }

    private fun restartSettings() = SettingsStore(prefs,
        encryptToken = { "encrypted:$it" }, decryptToken = { it.removePrefix("encrypted:") })

    private fun client(body: String) = OkHttpClient.Builder().addInterceptor { chain ->
        requests += chain.request()
        Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200)
            .message("Synthetic").body(body.toResponseBody()).build()
    }.build()

    private fun assertRoute(path: String, authenticated: Boolean = true) {
        val request = requests.last()
        assertEquals("https", request.url.scheme)
        assertEquals("lingxuapp.asia", request.url.host)
        assertEquals(443, request.url.port)
        assertEquals("/meeting$path", request.url.encodedPath)
        assertEquals(if (authenticated) "Bearer synthetic-token" else null, request.header("Authorization"))
    }

    @Test fun authenticatedApiUsesPublicRouteWithoutRewritingPersistedIdentity() = runBlocking {
        val before = prefs.all
        val api = ApiClient(settings, client("""{"device_id":"synthetic-device","name":"Synthetic","role":"main","user_id":"9001"}"""))
        assertEquals("synthetic-device", api.me().deviceId)
        assertRoute("/api/v1/me")
        assertEquals(before, prefs.all)
        val restarted = restartSettings()
        assertEquals(legacy, restarted.serverUrl)
        assertEquals(LocalDataScope.key(legacy, "9001"), restarted.localDataOwnerScope)
        assertEquals("synthetic-token", restarted.token)
        assertEquals("synthetic-device", restarted.deviceId)
        restarted.savePairing(legacy, "renewed-token", "renewed-device", "Synthetic", userId = "9001")
        assertEquals(LocalDataScope.key(legacy, "9001"), restarted.localDataOwnerScope)
        try {
            restarted.savePairing(legacy, "foreign-token", "foreign-device", "Synthetic", userId = "9002")
            fail("Retained files must still reject another owner")
        } catch (_: LocalDataOwnerMismatch) {
            assertEquals("renewed-token", restarted.token)
        }
    }

    @Test fun pairingAndAccountSessionRequestsUsePublicDeploymentPrefix() = runBlocking {
        val api = ApiClient(settings, client("""{"device_id":"synthetic-device","token":"synthetic-token","role":"main"}"""))
        api.pair(legacy, "SYNTHETIC", "Synthetic")
        assertRoute("/api/v1/pair", authenticated = false)
        api.logoutAccount(legacy, "synthetic-token")
        assertRoute("/api/v1/accounts/logout")
        assertEquals(legacy, settings.serverUrl)
    }

    @Test fun avatarOrganizationAndNoteImagesUsePublicDeploymentPrefix() = runBlocking {
        val before = prefs.all
        assertArrayEquals("image".toByteArray(), AccountProfileTransport(settings, client("image")).image("synthetic-image"))
        assertRoute("/api/v1/images/synthetic-image")
        assertTrue(OrganizationTransport(settings, client("""{"items":[]}""")).archives().isEmpty())
        assertRoute("/api/v1/archives")
        assertArrayEquals("image".toByteArray(), NoteEnhancementTransport(settings, client("image")).image("synthetic-image"))
        assertRoute("/api/v1/images/synthetic-image")
        assertEquals(before, prefs.all)
    }

    @Test fun personalSyncAndCoursePublicationKeepCapturedLegacyOwnerWhileUsingPublicRoutes() = runBlocking {
        val scope = settings.localDataOwnerScope
        val captured = PersonalSyncSession(legacy, settings.deviceUserId, scope, settings.token, settings.deviceId)
        var current: PersonalSyncSession? = captured
        val data = JsonObject(emptyMap())
        val body = Json.encodeToString(PersonalSyncReceipt(true, PersonalSyncItem("profile", "me", 1L, data), 1L))
        val transport = CapturedPersonalSyncTransport(captured, { current }, client(body))
        transport.submit(PersonalSyncOperation("synthetic-op", "me", "profile", baseRevision = 0L, data = data))
        assertRoute("/api/v1/personal-sync/operations")
        transport.publicationRequest("GET")
        assertRoute("/api/v1/personal-semesters")
        assertEquals(scope, transport.ownerScope)
        assertEquals(legacy, captured.serverUrl)
        current = PersonalSyncSession(legacy, captured.userId, scope, captured.credential, "replacement-device")
        try {
            transport.publicationRequest("GET")
            fail("Changed device must stop before transmission")
        } catch (_: PersonalSyncSessionChangedException) {
            assertEquals(2, requests.size)
        }
    }

    @Test fun clockMeasurementKeepsOriginalScopeAndPublicPrefix() = runBlocking {
        val base = 1_800_000_000_000L
        val probe = "0123456789abcdef0123456789abcdef"
        val captured = ServerClockSession(legacy, settings.deviceUserId, settings.localDataOwnerScope, settings.token, settings.deviceId)
        var reads = 0
        val transport = CapturedServerClockTransport(captured, { captured }, readClock = {
            val index = reads++
            ClockDeviceReading(base + index * 200L, 10_000L + index * 200L, "synthetic-instance")
        }, httpClient = client(Json.encodeToString(ServerClockResponse(1, probe, base + 5_000L, "server_system_wall", false))), newProbe = { probe })
        assertTrue(transport.measure() is ClockMeasurementResult.Accepted)
        assertRoute("/api/v1/clock")
        assertEquals(probe, requests.single().url.queryParameter("probe_id"))
        assertEquals(LocalDataScope.key(legacy, "9001"), transport.ownerScope)
    }

    @Test fun connectionFailuresExposeOnlySafeActionableCategories() = runBlocking {
        val failures = listOf(SSLException("private-token"), UnknownHostException("private-token"),
            SocketTimeoutException("private-token"), IOException("private-token"))
        for (failure in failures) {
            val http = OkHttpClient.Builder().addInterceptor { throw failure }.build()
            try {
                ApiClient(settings, http).me()
                fail("Expected a connection failure")
            } catch (error: ApiException) {
                assertEquals(NetworkPolicy.connectionError(failure), error.message)
                assertFalse(error.toString().contains("private-token"))
                assertTrue(settings.isPaired)
            }
        }
        assertEquals(4, failures.map(NetworkPolicy::connectionError).distinct().size)
    }
}
