package com.meetingnotes.app.data

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

class DailyBriefingTest {
    private val json = Json { ignoreUnknownKeys = true }
    private val server = "https://server.example"

    @Test
    fun `briefing payload decodes sections and tolerates unknown fields`() {
        val response = json.decodeFromString<BriefingResponse>(
            """{"briefing":{"id":"brief_1","date":"2026-12-22","headline":"今日新闻摘要","overview":"总览内容。",
            "key_points":["要点一","要点二","要点三"],
            "sections":[{"key":"top","title":"今日要闻","items":[
                {"title":"标题一","summary":"摘要一","source":"中国新闻网","url":"https://news.example.test/1","extra":1}
            ]}],
            "item_count":1,"source_count":1,"generated_at":"2026-12-21T23:00:00Z","model":"ignored"}}"""
        )
        val briefing = response.briefing!!
        assertEquals("2026-12-22", briefing.date)
        assertEquals(listOf("要点一", "要点二", "要点三"), briefing.keyPoints)
        assertEquals("今日要闻", briefing.sections[0].title)
        assertEquals("https://news.example.test/1", briefing.sections[0].items[0].url)
        assertEquals(1, briefing.itemCount)
        assertEquals(Instant.parse("2026-12-21T23:00:00Z"), parseBriefingInstant(briefing.generatedAt))

        assertNull(json.decodeFromString<BriefingResponse>("""{"briefing":null}""").briefing)
        val list = json.decodeFromString<BriefingListResponse>(
            """{"briefings":[{"id":"b","date":"2026-12-21","headline":"昨日","overview":"概览","item_count":8,"generated_at":"2026-12-20T23:00:00Z"}]}"""
        )
        assertEquals(1, list.briefings.size)
        assertEquals("昨日", list.briefings[0].headline)
        assertEquals(8, list.briefings[0].itemCount)
    }

    @Test
    fun `date and time labels are readable and bounded`() {
        assertEquals("12月22日", formatBriefingDateLabel("2026-12-22"))
        assertEquals("bad", formatBriefingDateLabel("bad"))
        assertEquals("2026-13-40", formatBriefingDateLabel("2026-13-40"))
        assertEquals("07:30", formatBriefingTimeLabel(DEFAULT_BRIEFING_TIME_MINUTES))
        assertEquals("00:00", formatBriefingTimeLabel(0))
        assertEquals("23:59", formatBriefingTimeLabel(1439))
        assertEquals("07:30", formatBriefingTimeLabel(-5))
        assertEquals("07:30", formatBriefingTimeLabel(2000))
        assertNull(parseBriefingInstant("not-a-time"))
        assertNull(parseBriefingInstant(null))
    }

    @Test
    fun `briefing endpoints use device auth and expected paths`() = runBlocking {
        val calls = mutableListOf<Triple<String, String, String?>>()
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            calls += Triple(
                request.method,
                request.url.encodedPath + (request.url.query?.let { "?$it" } ?: ""),
                request.header("Authorization"),
            )
            val path = request.url.encodedPath
            val body = when {
                path == "/api/v1/briefings/latest" ->
                    """{"briefing":{"id":"b1","date":"2026-12-22","headline":"标题","overview":"总览内容。","key_points":["要点"],"sections":[],"item_count":1,"source_count":1,"generated_at":"2026-12-21T23:00:00Z"}}"""
                path == "/api/v1/briefings" ->
                    """{"briefings":[{"id":"b1","date":"2026-12-22","headline":"标题","overview":"总览内容。","item_count":1,"generated_at":"2026-12-21T23:00:00Z"}]}"""
                else ->
                    """{"briefing":{"id":"b2","date":"2026-12-21","headline":"昨日","overview":"昨日总览。","key_points":[],"sections":[],"item_count":2,"source_count":2,"generated_at":"2026-12-20T23:00:00Z"}}"""
            }
            Response.Builder()
                .request(request)
                .protocol(Protocol.HTTP_1_1)
                .code(200)
                .message("Synthetic")
                .body(body.toResponseBody(null))
                .build()
        }.build()
        val prefs = MemoryPreferences()
        val settings = SettingsStore(
            prefs,
            encryptToken = { "test-encrypted:$it" },
            decryptToken = { it.removePrefix("test-encrypted:") },
        ).apply {
            savePairing(server, "synthetic-token", "synthetic-device", "Synthetic", userId = "9001")
        }
        val api = ApiClient(settings, client)

        val latest = api.latestBriefing()
        assertEquals("2026-12-22", latest?.date)
        val listed = api.listBriefings(limit = 99)
        assertEquals("b1", listed.single().id)
        val detail = api.briefingByDate("2026-12-21")
        assertEquals("b2", detail?.id)

        assertEquals(
            listOf(
                Triple("GET", "/api/v1/briefings/latest", "Bearer synthetic-token"),
                Triple("GET", "/api/v1/briefings?limit=30", "Bearer synthetic-token"),
                Triple("GET", "/api/v1/briefings/2026-12-21", "Bearer synthetic-token"),
            ),
            calls,
        )
    }

    @Test
    fun `briefing preferences default to enabled at 0730 and persist changes`() {
        val prefs = MemoryPreferences()
        val first = SettingsStore(prefs)
        assertTrue(first.briefingEnabled)
        assertEquals(450, first.briefingTimeMinutes)
        assertEquals("", first.lastBriefingNotifiedDate)

        first.briefingEnabled = false
        first.briefingTimeMinutes = 390
        first.lastBriefingNotifiedDate = "2026-12-22"

        val second = SettingsStore(prefs)
        assertEquals(false, second.briefingEnabled)
        assertEquals(390, second.briefingTimeMinutes)
        assertEquals("2026-12-22", second.lastBriefingNotifiedDate)

        second.briefingTimeMinutes = 5000
        assertEquals(1439, SettingsStore(prefs).briefingTimeMinutes)
        second.briefingTimeMinutes = -1
        assertEquals(0, SettingsStore(prefs).briefingTimeMinutes)
    }
}
