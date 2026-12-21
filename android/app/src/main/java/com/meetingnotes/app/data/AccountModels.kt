package com.meetingnotes.app.data

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
data class AccountIdentity(
    val id: String,
    // Keep username for older account responses while accepting the email contract.
    val username: String = "",
    val email: String = "",
    @SerialName("display_name") val displayName: String = "",
) {
    init { UserIdValidation.requireAllowed(id) }
}

@Serializable
data class AccountProfile(
    val nickname: String? = null,
    @SerialName("avatar_id") val avatarId: String? = null,
    val grade: String? = null,
    @SerialName("user_id") val userId: String? = null,
    val school: String? = null,
    @SerialName("avatar_asset_id") val avatarAssetId: String? = null,
    @SerialName("updated_at") val updatedAt: String? = null,
) {
    init { userId?.let(UserIdValidation::requireAllowed) }
}

@Serializable
data class AccountProfileResponse(
    val profile: AccountProfile? = null,
)

object AccountProfileOptions {
    val avatarIds: List<String> = (1..8).map { "avatar-%02d".format(it) }
    val grades: List<String> = listOf(
        "小学一年级", "小学二年级", "小学三年级", "小学四年级", "小学五年级", "小学六年级",
        "初中一年级", "初中二年级", "初中三年级",
        "高中一年级", "高中二年级", "高中三年级",
        "大学一年级", "大学二年级", "大学三年级", "大学四年级",
        "硕士研究生", "博士研究生", "其他",
    )

    fun validate(profile: AccountProfile): AccountProfile {
        val nickname = AccountNicknameValidation.validate(profile.nickname.orEmpty())
        require(profile.avatarId == null || profile.avatarId in avatarIds) { "请选择内置头像" }
        require(profile.grade == null || profile.grade in grades) { "请选择列表中的年级" }
        val school = java.text.Normalizer.normalize(profile.school.orEmpty(), java.text.Normalizer.Form.NFKC).trim()
        require(school.codePointCount(0, school.length) <= 100) { "学校最多 100 个字符" }
        require(school.none { Character.isISOControl(it) }) { "学校不能包含控制字符" }
        return profile.copy(nickname = nickname, school = school.ifBlank { null })
    }
}

object AccountNicknameValidation {
    private val blockedTerms = listOf("傻逼", "傻屄", "操你妈", "草你妈", "去你妈", "fuck", "nigger")

    fun validate(raw: String): String {
        val nickname = java.text.Normalizer.normalize(raw, java.text.Normalizer.Form.NFKC).trim()
        require(nickname.isNotEmpty()) { "请填写昵称" }
        require(nickname.codePointCount(0, nickname.length) <= 32) { "昵称最多 32 个字符" }
        require(nickname.codePoints().toArray().none { point ->
            Character.isISOControl(point) || Character.getType(point) == Character.SURROGATE.toInt() ||
                point in 0x202a..0x202e || point in 0x2066..0x2069 || point == 0x200b || point == 0xfeff
        }) { "昵称不能包含控制字符" }
        val compact = nickname.lowercase(java.util.Locale.ROOT).filter { ch ->
            !ch.isWhitespace() && Character.getType(ch).toInt() !in setOf(
                Character.CONNECTOR_PUNCTUATION.toInt(), Character.DASH_PUNCTUATION.toInt(),
                Character.START_PUNCTUATION.toInt(), Character.END_PUNCTUATION.toInt(),
                Character.INITIAL_QUOTE_PUNCTUATION.toInt(), Character.FINAL_QUOTE_PUNCTUATION.toInt(),
                Character.OTHER_PUNCTUATION.toInt(),
            )
        }
        require(blockedTerms.none { it in compact }) { "昵称包含不适宜内容，请换一个昵称" }
        return nickname
    }
}

object AccountEmailValidation {
    fun isValid(value: String): Boolean {
        if (value.length !in 3..254 || value.any { it.isWhitespace() }) return false
        val parts = value.split('@')
        if (parts.size != 2) return false
        val (local, domain) = parts
        if (local.isBlank() || local.length > 64 || local.startsWith('.') || local.endsWith('.') || ".." in local) return false
        if (domain.length !in 3..253 || '.' !in domain || domain.startsWith('.') || domain.endsWith('.') || ".." in domain) return false
        return domain.split('.').all { label ->
            label.isNotEmpty() && label.length <= 63 && label.first().isLetterOrDigit() && label.last().isLetterOrDigit() &&
                label.all { it.isLetterOrDigit() || it == '-' }
        }
    }
}

@Serializable
data class AccountSession(
    val user: AccountIdentity,
    val token: String,
    @SerialName("expires_at") val expiresAt: String,
) {
    override fun toString(): String = "AccountSession(user=$user, token=[redacted], expiresAt=$expiresAt)"
}

@Serializable
internal data class AccountPairingCode(
    val code: String,
    @SerialName("expires_at") val expiresAt: String,
)
