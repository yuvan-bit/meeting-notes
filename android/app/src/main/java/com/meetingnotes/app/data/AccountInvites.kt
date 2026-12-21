package com.meetingnotes.app.data

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

@Serializable
data class AccountInvite(
    val id: String = "",
    @SerialName("created_at") val createdAt: String = "",
    @SerialName("expires_at") val expiresAt: String = "",
    @SerialName("revoked_at") val revokedAt: String? = null,
    @SerialName("used_at") val usedAt: String? = null,
    @SerialName("max_uses") val maxUses: Int = 1,
    @SerialName("used_count") val usedCount: Int = 0,
    val status: String = "active",
)

@Serializable
data class AccountInviteList(
    val invites: List<AccountInvite> = emptyList(),
    @SerialName("active_limit") val activeLimit: Int = 3,
    @SerialName("daily_limit") val dailyLimit: Int = 5,
    @SerialName("remaining_active") val remainingActive: Int = 3,
    @SerialName("remaining_daily") val remainingDaily: Int = 5,
)

@Serializable
data class CreatedAccountInvite(
    val id: String = "",
    val code: String = "",
    @SerialName("created_at") val createdAt: String = "",
    @SerialName("expires_at") val expiresAt: String = "",
    @SerialName("max_uses") val maxUses: Int = 1,
    @SerialName("used_count") val usedCount: Int = 0,
    val status: String = "active",
) {
    override fun toString(): String =
        "CreatedAccountInvite(id=$id, code=[redacted], expiresAt=$expiresAt, maxUses=$maxUses, " +
            "usedCount=$usedCount, status=$status)"
}

@Serializable
data class AccountInviteCreated(
    val invite: CreatedAccountInvite = CreatedAccountInvite(),
)

fun inviteStatusLabel(status: String): String = when (status) {
    "active" -> "可用"
    "used" -> "已用完"
    "expired" -> "已过期"
    "revoked" -> "已撤销"
    else -> "状态未知"
}

fun formatInviteExpiry(raw: String, zone: ZoneId = ZoneId.systemDefault()): String =
    runCatching {
        DateTimeFormatter.ofPattern("MM-dd HH:mm").withZone(zone).format(Instant.parse(raw))
    }.getOrDefault(raw.take(16).replace('T', ' '))
