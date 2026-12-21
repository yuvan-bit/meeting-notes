package com.meetingnotes.app.course

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.runBlocking
import okhttp3.HttpUrl.Companion.toHttpUrl

class AcademicPortalTest {
    @Test fun navigationResumesAtMostOncePerUserAction() {
        val initial = AcademicPortalReadFlow(12_000)
        val waiting = requireNotNull(initial.navigated(1_000))
        assertTrue(waiting.waitingForPage)
        val resumed = requireNotNull(waiting.pageReady(2_000))
        assertTrue(resumed.resumed)
        assertFalse(resumed.waitingForPage)
        assertNull(resumed.navigated(3_000))
        assertNull(resumed.pageReady(3_000))
    }

    @Test fun redirectsWhileWaitingDoNotExtendTheOriginalDeadline() {
        var flow = requireNotNull(AcademicPortalReadFlow(12_000).navigated(1_000))
        for (now in listOf(2_000L, 4_000L, 11_999L)) {
            flow = requireNotNull(flow.navigated(now))
            assertEquals(12_000L, flow.deadlineMillis)
            assertFalse(flow.resumed)
        }
        assertNull(flow.navigated(12_000))
        assertNull(flow.pageReady(12_000))
    }

    @Test fun initialAndResumedReadsShareTheSameDeadline() {
        val initial = AcademicPortalReadFlow(12_000)
        assertNull(initial.pageReady(1_000))
        val resumed = requireNotNull(requireNotNull(initial.navigated(11_000)).pageReady(11_500))
        assertEquals(12_000L, resumed.deadlineMillis)
        assertEquals(500L, resumed.deadlineMillis - 11_500)
    }

    private val ready = """{"cells":[["周一","1-2","合成课程\n周数:1-8周\n地点:A101\n教师:示例"]],"other":false,"pending":false,"skipped":0,"state":"ready","action":""}"""
    private fun waiting(action: String) = """{"cells":[],"other":false,"pending":false,"skipped":0,"state":"waiting","action":"$action"}"""

    @Test fun currentPageSnapshotReachesTheImportTable() = runBlocking {
        val result = readAcademicPortalTable("fixture", evaluate = { _, callback -> callback(ready) })
        assertTrue(result.csv.contains("合成课程"))
        assertTrue(result.csv.contains("\"1-2\""))
        assertTrue(result.csv.contains("\"A101\""))
    }

    @Test fun missingJavascriptCallbackTimesOutAndLateCallbackIsIgnored() = runBlocking {
        var late: ((String?) -> Unit)? = null
        try {
            readAcademicPortalTable("fixture", timeoutMillis = 80, evaluate = { _, callback -> late = callback })
            fail("A missing WebView callback must not leave recognition running")
        } catch (_: TimeoutCancellationException) { }
        requireNotNull(late)(ready)
        // A new attempt works after the previous one timed out.
        assertTrue(readAcademicPortalTable("fixture", evaluate = { _, callback -> callback(ready) }).csv.contains("合成课程"))
    }

    @Test fun javascriptInvocationFailureIsReported() = runBlocking {
        try {
            readAcademicPortalTable("fixture", evaluate = { _, _ -> throw IllegalStateException("fixture") })
            fail("A synchronous WebView error must propagate to the visible error handler")
        } catch (_: IllegalStateException) { }
    }

    @Test fun listSwitchAndQueryEachRunOnceBeforeReadingReadyCourses() = runBlocking {
        val calls = mutableListOf<String>()
        val messages = mutableListOf<String>()
        val replies = ArrayDeque(listOf(waiting("list"), waiting("query"), ready))
        val result = readAcademicPortalTable("__PORTAL_ALLOW_LIST_SWITCH__ __PORTAL_ALLOW_QUERY__",
            evaluate = { code, callback -> calls.add(code); callback(replies.removeFirst()) },
            onProgress = messages::add,
        )
        assertEquals(listOf("true true", "false true", "false false"), calls)
        assertEquals(3, messages.size)
        assertTrue(result.csv.contains("合成课程"))
    }

    @Test fun emptyPageGivesAnActionableFailure() = runBlocking {
        try {
            readAcademicPortalTable("fixture", evaluate = { _, callback -> callback(waiting("").replace("waiting", "empty")) })
            fail("An empty page must not appear to succeed")
        } catch (e: IllegalArgumentException) {
            assertTrue(e.message.orEmpty().contains("学年"))
        }
    }

    @Test fun resumedPageReadsWithoutRepeatingTheQueryOrListNavigation() = runBlocking {
        var code = ""
        val result = readAcademicPortalTable("__PORTAL_ALLOW_LIST_SWITCH__ __PORTAL_ALLOW_QUERY__", allowPageActions = false,
            evaluate = { script, callback -> code = script; callback(ready) },
        )
        assertEquals("false false", code)
        assertTrue(result.csv.contains("合成课程"))
    }

    @Test fun nullMalformedAndScriptFailuresHaveDifferentVisibleHints() {
        for ((raw, hint) in listOf(
            "null" to "加载", "{}" to "格式", waiting("").replace("waiting", "script_error") to "异常",
            waiting("").replace("waiting", "script_error").dropLast(1) +
                ",\"errorPhase\":\"pending_style\",\"errorName\":\"TypeError\"}" to "异常",
            waiting("").replace("waiting", "wrong_page") to "个人课表",
        )) {
            try { decodePortalSnapshot(raw); fail("Invalid snapshot accepted") }
            catch (e: IllegalArgumentException) { assertTrue(e.message.orEmpty(), e.message.orEmpty().contains(hint)) }
        }
    }

    @Test fun snapshotReviewFlagsArePreserved() {
        val result = parsePortalSnapshot(ready.replace("\"other\":false", "\"other\":true")
            .replace("\"pending\":false", "\"pending\":true").replace("\"skipped\":0", "\"skipped\":2"))
        assertTrue(result.warnings.any { it.contains("2 行") })
        assertTrue(result.warnings.any { it.contains("待筛选") })
        assertTrue(result.warnings.any { it.contains("其他课程") })
    }

    @Test fun upgradesSchoolRedirectWhilePreservingEncodedLoginAndCourseParameters() {
        val redirect = "http://jwxt.hbc.edu.cn/jwglxt/kbcx/xskbcx_cxXskbcxIndex.html".toHttpUrl().newBuilder()
            .addQueryParameter("ticket", "synthetic+ticket&= value")
            .addQueryParameter("gnmkdm", "N2151").addQueryParameter("layout", "default").build()
        val secure = requireNotNull(academicPortalHttpsUpgrade(redirect.toString())).toHttpUrl()
        assertEquals("https", secure.scheme)
        assertEquals(443, secure.port)
        assertEquals(redirect.encodedPath, secure.encodedPath)
        assertEquals(redirect.encodedQuery, secure.encodedQuery)
        assertEquals("jwxt.hbc.edu.cn", academicPortalHost(secure.toString()))
        assertEquals("https://cas.hbc.edu.cn/cas/login", academicPortalHttpsUpgrade("http://cas.hbc.edu.cn/cas/login"))
    }

    @Test fun refusesHttpForOtherHostsCredentialsAndPorts() {
        for (url in listOf(
            "http://evil.example/cas/login", "http://jwxt.hbc.edu.cn.evil.example/",
            "http://user:pass@jwxt.hbc.edu.cn/", "http://jwxt.hbc.edu.cn:8080/",
            "http://open.work.weixin.qq.com/", "http://other.hbc.edu.cn/",
            "https://jwxt.hbc.edu.cn/", "javascript:alert(1)",
        )) assertNull(url, academicPortalHttpsUpgrade(url))
    }

    @Test fun portalHostWhitelistIsUnchanged() {
        assertEquals("cas.hbc.edu.cn", academicPortalHost("https://cas.hbc.edu.cn/cas/login?service=x"))
        assertEquals("jwxt.hbc.edu.cn", academicPortalHost("https://jwxt.hbc.edu.cn/jwglxt/kbcx/index.html"))
        assertEquals("open.work.weixin.qq.com", academicPortalHost("https://open.work.weixin.qq.com/wwopen/sso/qrConnect?appid=x"))
        assertEquals("login.work.weixin.qq.com", academicPortalHost("https://login.work.weixin.qq.com/"))
        assertNull(academicPortalHost("http://cas.hbc.edu.cn/cas/login"))
        assertNull(academicPortalHost("https://evil.example/cas/login"))
        assertNull(academicPortalHost("https://cas.hbc.edu.cn:444/cas/login"))
        assertNull(academicPortalHost("https://user:pass@cas.hbc.edu.cn/cas/login"))
        assertNull(academicPortalHost(null))
    }
}
