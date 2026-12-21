package com.meetingnotes.app.course

import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/** Opt-in public, unsigned QR probe. Does not scan or complete a login. */
class AcademicQrLiveProbeTest {
    @Test fun publicQrImageAndWaitingStatusUseProductionClient() {
        assumeTrue(System.getenv("ACADEMIC_QR_LIVE_PROBE") == "true")
        val userAgent = "Mozilla/5.0 (Linux; Android 15) AppleWebKit/537.36 (KHTML, like Gecko) Version/4.0 Chrome/141.0.0.0 Mobile Safari/537.36"
        val client = OkHttpClient.Builder().callTimeout(25, TimeUnit.SECONDS).build()
        val request = Request.Builder()
            .url("https://jwxt.hbc.edu.cn/jwglxt/kbcx/xskbcx_cxXskbcxIndex.html?gnmkdm=N2151&layout=default")
            .header("User-Agent", userAgent).build()
        val entry = client.newCall(request).execute().use { response ->
            assertTrue(response.isSuccessful)
            assertEquals("cas.hbc.edu.cn", response.request.url.host)
            val html = requireNotNull(response.body).string()
            val src = Regex("""<iframe[^>]*id="qrcodeIframe"[^>]*src="([^"]+)"""")
                .find(html)?.groupValues?.get(1) ?: error("Public school QR entry missing")
            // Same service-preserving callback that CAS applies in its own ready handler.
            val callback = response.request.url.newBuilder()
                .setQueryParameter("client_name", "QyWeiXinClient").build()
            requireNotNull(response.request.url.resolve(src.replace("&amp;", "&")))
                .newBuilder().setQueryParameter("redirect_uri", callback.toString()).build()
        }
        runBlocking {
            val qrClient = AcademicQrLoginClient(userAgent)
            val session = qrClient.create(entry.toString())
            assertTrue(session.image.isNotEmpty())
            val png = byteArrayOf(0x89.toByte(), 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a)
            val jpeg = byteArrayOf(0xff.toByte(), 0xd8.toByte(), 0xff.toByte())
            assertTrue(session.image.take(8).toByteArray().contentEquals(png) ||
                session.image.take(3).toByteArray().contentEquals(jpeg))
            assertEquals(AcademicQrStatus.WAITING, qrClient.poll(session, null).status)
        }
    }
}
