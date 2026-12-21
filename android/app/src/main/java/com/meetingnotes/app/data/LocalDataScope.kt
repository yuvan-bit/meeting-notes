package com.meetingnotes.app.data

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

const val LEGACY_USER_ID = "legacy-owner"
const val LOCAL_DATA_OWNER_MESSAGE = "本机资料属于其他账号，暂不支持直接切换；原资料保留"

/**
 * Account IDs are serialized as strings so they remain lossless on every client,
 * but ordinary account IDs are decimal digits only. The legacy owner is the
 * compatibility sentinel used by installs created before account identities
 * were introduced; it is not a user-created account.
 */
object UserIdValidation {
    private val numeric = Regex("[0-9]+")

    fun isNumeric(value: String): Boolean = numeric.matches(value)

    fun isAllowed(value: String): Boolean = value == LEGACY_USER_ID || isNumeric(value)

    fun requireAllowed(value: String): String {
        require(isAllowed(value)) { "服务器返回的账号 ID 无效：普通用户 ID 必须是数字" }
        return value
    }
}

class LocalDataOwnerMismatch : IllegalStateException(LOCAL_DATA_OWNER_MESSAGE)

/** Local recordings and school data remain bound after disconnecting a device. */
object LocalDataScope {
    fun key(serverUrl: String, userId: String): String {
        val normalizedServer = SettingsStore.normalizeUrl(serverUrl)
        require(normalizedServer.isNotBlank()) { "请填写服务器地址" }
        return Json.encodeToString(listOf(normalizedServer, UserIdValidation.requireAllowed(userId)))
    }

    fun permits(boundScope: String, serverUrl: String, userId: String): Boolean {
        val candidate = key(serverUrl, userId)
        return boundScope.isBlank() || boundScope == candidate
    }
}
