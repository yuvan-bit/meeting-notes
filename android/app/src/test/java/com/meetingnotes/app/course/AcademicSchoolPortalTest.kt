package com.meetingnotes.app.course

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class AcademicSchoolPortalTest {
    @Test fun directoryIncludesWuhanCityCollegeKingosoftPreset() {
        val school = AcademicSchoolDirectory.schools.single { it.id == "wuhan-city-college" }
        assertEquals("武汉城市学院", school.name)
        assertEquals("https://jw.wic.edu.cn/cas/login.action", school.entryUrl)
        assertEquals(AcademicSystem.KingoSoft, school.system)
        assertTrue(school.guide.contains("学期课表"))
        assertEquals("jw.wic.edu.cn", academicUrlHost(school.entryUrl))
    }

    @Test fun normalizesSchoolEntryUrlsToHttpsWithoutFragment() {
        assertEquals("https://jw.wic.edu.cn/cas/login.action", normalizeAcademicSchoolUrl("  https://jw.wic.edu.cn/cas/login.action  "))
        assertEquals("https://jw.wic.edu.cn/cas/login.action", normalizeAcademicSchoolUrl("jw.wic.edu.cn/cas/login.action"))
        assertEquals("https://jw.wic.edu.cn/cas/login.action", normalizeAcademicSchoolUrl("http://jw.wic.edu.cn/cas/login.action"))
        assertEquals("https://jw.example.edu.cn/kb?term=1", normalizeAcademicSchoolUrl("https://jw.example.edu.cn/kb?term=1#week"))
        assertEquals("https://jw.example.edu.cn:8443/kb", normalizeAcademicSchoolUrl("https://jw.example.edu.cn:8443/kb"))
    }

    @Test fun buildCustomSchoolForManualUrl() {
        val school = customAcademicSchool("https://jw.example.edu.cn/kb")
        assertEquals("custom-jw.example.edu.cn", school.id)
        assertEquals("jw.example.edu.cn", school.name)
        assertEquals("https://jw.example.edu.cn/kb", school.entryUrl)
        assertEquals(AcademicSystem.KingoSoft, school.system)
        assertTrue(school.guide.contains("青果"))
    }

    @Test fun rejectsNonHttpsLocalPrivateCredentialAndMalformedUrls() {
        val rejected = listOf(
            "", "   ", "javascript:alert(1)", "ftp://jw.example.edu.cn/kb", "file:///etc/passwd",
            "https://localhost/kb", "https://jw.localhost/kb", "https://jw.local/kb", "https://intranet/kb",
            "https://127.0.0.1/kb", "https://192.168.1.5/kb", "https://10.0.0.8/kb", "https://[::1]/kb",
            "https://user:pass@jw.example.edu.cn/kb", "https://jw.example.edu.cn:0/kb",
            "https://jw.example.edu.cn/kb with space", "https://jw.example.edu.cn/" + "a".repeat(2050),
        )
        for (value in rejected) {
            try {
                normalizeAcademicSchoolUrl(value)
                fail("Unsafe URL accepted: $value")
            } catch (e: IllegalArgumentException) {
                assertTrue(e.message.orEmpty().isNotBlank())
            }
        }
    }

    @Test fun hostParserNeverLeaksPathOrQuery() {
        assertEquals("", academicUrlHost(null))
        assertEquals("", academicUrlHost("not a url"))
        val host = academicUrlHost("https://jw.example.edu.cn/path?token=synthetic#frag")
        assertEquals("jw.example.edu.cn", host)
        assertFalse(host.contains("token"))
    }
}
