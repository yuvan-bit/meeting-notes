package com.meetingnotes.app.data

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AccountProfileOptionsTest {
    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun `profile response tolerates missing profile and defaults`() {
        assertNull(json.decodeFromString<AccountProfileResponse>("{}").profile)
        assertEquals(AccountProfile(), json.decodeFromString<AccountProfile>("{}"))
    }

    @Test
    fun `profile response decodes the service envelope`() {
        val response = json.decodeFromString<AccountProfileResponse>(
            """{"profile":{"user_id":"1001","email":"person@example.com","nickname":"小聆","avatar_id":"avatar-02","grade":"初中一年级","updated_at":"2026-12-17T00:00:00Z"}}"""
        )
        assertEquals(AccountProfile("小聆", "avatar-02", "初中一年级", userId = "1001", updatedAt = "2026-12-17T00:00:00Z"), response.profile)
    }

    @Test
    fun `profile options keep bounded nickname and known avatar and grade`() {
        val profile = AccountProfileOptions.validate(AccountProfile("  小聆  ", "avatar-03", "高中二年级"))
        assertEquals("小聆", profile.nickname)
        assertEquals(8, AccountProfileOptions.avatarIds.size)
    }

    @Test(expected = IllegalArgumentException::class)
    fun `blank nickname cannot be saved`() {
        AccountProfileOptions.validate(AccountProfile("   ", "avatar-01", null))
    }

    @Test(expected = IllegalArgumentException::class)
    fun `unknown avatar cannot be saved`() {
        AccountProfileOptions.validate(AccountProfile("阿聆", "https://example.invalid/avatar.png", null))
    }

    @Test(expected = IllegalArgumentException::class)
    fun `unknown grade cannot be saved`() {
        AccountProfileOptions.validate(AccountProfile("阿聆", "avatar-01", "大三"))
    }

    @Test
    fun `email validation accepts common addresses and rejects malformed input`() {
        org.junit.Assert.assertTrue(AccountEmailValidation.isValid("person.name+test@example.edu"))
        org.junit.Assert.assertTrue(AccountEmailValidation.isValid("名字@example.cn"))
        org.junit.Assert.assertFalse(AccountEmailValidation.isValid("person@localhost"))
        org.junit.Assert.assertFalse(AccountEmailValidation.isValid("person..name@example.com"))
        org.junit.Assert.assertFalse(AccountEmailValidation.isValid(" person@example.com "))
        org.junit.Assert.assertFalse(AccountEmailValidation.isValid("person@@example.com"))
    }

    @Test
    fun `nickname counts unicode code points and rejects obfuscated forbidden terms`() {
        assertEquals("🌳".repeat(32), AccountNicknameValidation.validate("🌳".repeat(32)))
        listOf("🌳".repeat(33), "ｆｕｃｋ", "f.u.c.k", "小\u202e明", "小\n明").forEach { invalid ->
            try { AccountNicknameValidation.validate(invalid); org.junit.Assert.fail("Expected rejected nickname") }
            catch (_: IllegalArgumentException) { }
        }
        assertNull(AccountProfileOptions.validate(AccountProfile(nickname = "名字", school = "  ")).school)
    }
}
