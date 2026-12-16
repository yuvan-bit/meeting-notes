package com.meetingnotes.app.course

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AcademicPortalTest {
    @Test fun ignoresAutomaticFaviconAndOptionalResourceErrors() {
        assertTrue(isIgnorableLoginResource("https://cas.hbc.edu.cn/favicon.ico"))
        assertTrue(isIgnorableLoginResource("https://open.work.weixin.qq.com/favicon.ico?v=2"))
        assertTrue(isIgnorableLoginResource("https://cas.hbc.edu.cn/cas/apple-touch-icon.png"))
        assertTrue(isIgnorableLoginResource("https://cas.hbc.edu.cn/cas/js/login/login.js.map"))
    }

    @Test fun keepsErrorsForLoginDocumentsAndScripts() {
        assertFalse(isIgnorableLoginResource("https://open.work.weixin.qq.com/wwopen/sso/qrConnect"))
        assertFalse(isIgnorableLoginResource("https://cas.hbc.edu.cn/cas/js/login/login.js?v=1"))
        assertFalse(isIgnorableLoginResource("https://cas.hbc.edu.cn/cas/assets/css/style.css"))
        assertFalse(isIgnorableLoginResource("https://cas.hbc.edu.cn/cas/login"))
        assertFalse(isIgnorableLoginResource("https://cas.hbc.edu.cn/"))
        assertFalse(isIgnorableLoginResource(null))
        assertFalse(isIgnorableLoginResource("not a url"))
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
