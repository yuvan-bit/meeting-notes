package com.meetingnotes.app.data

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.json.Json
import kotlinx.serialization.encodeToString

enum class UiStyle(val storageValue: String) {
    EXISTING("existing"),
    CUTAWAY("cutaway");

    companion object {
        fun fromStored(value: String?): UiStyle =
            values().firstOrNull { it.storageValue == value } ?: EXISTING
    }
}

class SettingsStore internal constructor(
    private val prefs: SharedPreferences,
    private val encryptToken: (String) -> String? = TokenCipher::encrypt,
    private val decryptToken: (String) -> String? = TokenCipher::decrypt,
) {
    constructor(context: Context) : this(
        context.applicationContext.getSharedPreferences("meeting_settings", Context.MODE_PRIVATE)
    )

    @Volatile
    private var cachedToken: String? = null
    @Volatile
    private var ownerScopeDurable = true
    @Volatile
    private var authenticationInvalidated = prefs.getBoolean(KEY_AUTH_INVALIDATED, false)
    private val mutableAuthenticationState = MutableStateFlow(false)
    val authenticationState: StateFlow<Boolean> = mutableAuthenticationState.asStateFlow()
    private val mutableUiStyleState = MutableStateFlow(
        UiStyle.fromStored(prefs.getString(KEY_UI_STYLE, null)),
    )
    val uiStyleState: StateFlow<UiStyle> = mutableUiStyleState.asStateFlow()
    private val mutableAccountProfileRevision = MutableStateFlow(0)

    /** Bumped whenever the cached account profile changes so the Today cover can refresh its avatar. */
    val accountProfileRevision: StateFlow<Int> = mutableAccountProfileRevision.asStateFlow()

    val localDataOwnerScope: String
        get() = prefs.getString(KEY_LOCAL_DATA_OWNER_SCOPE, "").orEmpty()

    val deviceUserId: String
        get() {
            val value = prefs.getString(KEY_DEVICE_USER_ID, LEGACY_USER_ID).orEmpty()
            return value.takeIf(UserIdValidation::isAllowed) ?: LEGACY_USER_ID
        }

    var serverUrl: String
        get() = prefs.getString(KEY_SERVER_URL, "").orEmpty()
        set(value) {
            synchronized(this) {
                prefs.edit().putString(KEY_SERVER_URL, normalizeUrl(value)).apply()
            }
        }

    var token: String
        get() {
            cachedToken?.let { return it }
            val encrypted = prefs.getString(KEY_TOKEN_ENCRYPTED, "").orEmpty()
            if (encrypted.isNotBlank()) {
                decryptToken(encrypted)?.let {
                    cachedToken = it
                    return it
                }
            }
            val legacy = prefs.getString(KEY_TOKEN, "").orEmpty()
            if (legacy.isNotBlank()) {
                val migrated = encryptToken(legacy)
                if (migrated != null) {
                    val saved = prefs.edit()
                        .putString(KEY_TOKEN_ENCRYPTED, migrated)
                        .remove(KEY_TOKEN)
                        .commit()
                    if (!saved) return ""
                } else {
                    return ""
                }
                cachedToken = legacy
                return legacy
            }
            cachedToken = ""
            return ""
        }
        private set(value) {
            cachedToken = value
            val encrypted = checkNotNull(encryptToken(value)) { "无法安全保存凭据，请解锁设备后重试" }
            val editor = prefs.edit()
            editor.putString(KEY_TOKEN_ENCRYPTED, encrypted).remove(KEY_TOKEN)
            editor.apply()
        }

    var deviceId: String
        get() = prefs.getString(KEY_DEVICE_ID, "").orEmpty()
        private set(value) {
            prefs.edit().putString(KEY_DEVICE_ID, value).apply()
        }

    var deviceName: String
        get() = prefs.getString(KEY_DEVICE_NAME, "").orEmpty()
        private set(value) {
            prefs.edit().putString(KEY_DEVICE_NAME, value).apply()
        }

    var deviceKind: String
        get() = prefs.getString(KEY_DEVICE_KIND, "main").orEmpty().ifBlank { "main" }
        private set(value) {
            prefs.edit().putString(KEY_DEVICE_KIND, value).apply()
        }

    var chatCaptureEnabled: Boolean
        get() = prefs.getBoolean(KEY_CHAT_CAPTURE, false)
        set(value) {
            if (value == chatCaptureEnabled) return
            prefs.edit().putBoolean(KEY_CHAT_CAPTURE, value)
                .putLong(KEY_CAPTURE_SINCE, if (value) System.currentTimeMillis() else Long.MAX_VALUE)
                .apply()
        }

    val chatCaptureEnabledSinceMs: Long
        get() = prefs.getLong(KEY_CAPTURE_SINCE, Long.MAX_VALUE)

    init {
        // Old builds only persisted this URL after pairing. It survives unpairing,
        // so prior local recordings cannot accidentally be claimed by a new login.
        if (localDataOwnerScope.isBlank() && serverUrl.isNotBlank()) {
            ownerScopeDurable = prefs.edit().putString(
                KEY_LOCAL_DATA_OWNER_SCOPE, LocalDataScope.key(serverUrl, LEGACY_USER_ID),
            ).commit()
        }
        if (chatCaptureEnabled && !prefs.contains(KEY_CAPTURE_SINCE)) {
            prefs.edit().putLong(KEY_CAPTURE_SINCE, System.currentTimeMillis()).apply()
        }
        mutableAuthenticationState.value = isPaired

    }

    var digestEnabled: Boolean
        get() = prefs.getBoolean(KEY_DIGEST, true)
        set(value) {
            prefs.edit().putBoolean(KEY_DIGEST, value).apply()
        }

    var urgentNotify: Boolean
        get() = prefs.getBoolean(KEY_URGENT, false)
        set(value) {
            prefs.edit().putBoolean(KEY_URGENT, value).apply()
        }

    var briefingEnabled: Boolean
        get() = prefs.getBoolean(KEY_BRIEFING_ENABLED, true)
        set(value) {
            prefs.edit().putBoolean(KEY_BRIEFING_ENABLED, value).apply()
        }

    var briefingTimeMinutes: Int
        get() {
            val stored = prefs.getInt(KEY_BRIEFING_TIME, DEFAULT_BRIEFING_TIME_MINUTES)
            return if (stored in 0 until 24 * 60) stored else DEFAULT_BRIEFING_TIME_MINUTES
        }
        set(value) {
            prefs.edit().putInt(KEY_BRIEFING_TIME, value.coerceIn(0, 24 * 60 - 1)).apply()
        }

    var lastBriefingNotifiedDate: String
        get() = prefs.getString(KEY_BRIEFING_NOTIFIED, "").orEmpty()
        set(value) {
            prefs.edit().putString(KEY_BRIEFING_NOTIFIED, value.take(10)).apply()
        }

    fun setUiStyle(style: UiStyle) {
        prefs.edit().putString(KEY_UI_STYLE, style.storageValue).apply()
        mutableUiStyleState.value = style
    }

    var extraPackages: List<String>
        get() = prefs.getString(KEY_EXTRA_PACKAGES, "").orEmpty()
            .split(",")
            .map { it.trim() }
            .filter { it.isNotBlank() }
        set(value) {
            prefs.edit().putString(KEY_EXTRA_PACKAGES, value.joinToString(",")).apply()
        }

    var lastSourceSyncAt: Long
        get() = prefs.getLong(KEY_SOURCE_SYNC, 0L)
        set(value) {
            prefs.edit().putLong(KEY_SOURCE_SYNC, value).apply()
        }

    var lastChatUploadError: String
        get() = prefs.getString(KEY_LAST_UPLOAD_ERROR, "").orEmpty()
        set(value) {
            prefs.edit().putString(KEY_LAST_UPLOAD_ERROR, value.take(300)).apply()
        }

    var lastChatUploadAt: Long
        get() = prefs.getLong(KEY_LAST_UPLOAD_AT, 0L)
        set(value) {
            prefs.edit().putLong(KEY_LAST_UPLOAD_AT, value).apply()
        }

    val isPaired: Boolean
        get() = ownerScopeDurable && !authenticationInvalidated &&
            serverUrl.isNotBlank() && token.isNotBlank() &&
            LocalDataScope.permits(localDataOwnerScope, serverUrl, deviceUserId)

    fun requirePairingOwner(serverUrl: String, userId: String) {
        UserIdValidation.requireAllowed(userId)
        if (!LocalDataScope.permits(localDataOwnerScope, serverUrl, userId)) {
            throw LocalDataOwnerMismatch()
        }
    }

    @Synchronized
    fun savePairing(
        serverUrl: String,
        token: String,
        deviceId: String,
        deviceName: String,
        deviceKind: String = "main",
        digestEnabled: Boolean = true,
        userId: String = LEGACY_USER_ID,
    ) {
        UserIdValidation.requireAllowed(userId)
        requirePairingOwner(serverUrl, userId)
        require(token.isNotBlank() && deviceId.isNotBlank()) { "服务器未返回有效的设备凭据" }
        // Persist the ownership decision before making any new credential usable.
        ownerScopeDurable = prefs.edit().putString(
            KEY_LOCAL_DATA_OWNER_SCOPE, LocalDataScope.key(serverUrl, userId),
        ).commit()
        check(ownerScopeDurable) { "无法安全保存本机资料归属，请稍后再试" }
        val encrypted = checkNotNull(encryptToken(token)) { "无法安全保存凭据，请解锁设备后重试" }
        val editor = prefs.edit()
            .putString(KEY_SERVER_URL, normalizeUrl(serverUrl))
            .putString(KEY_DEVICE_ID, deviceId)
            .putString(KEY_DEVICE_NAME, deviceName)
            .putString(KEY_DEVICE_KIND, deviceKind)
            .putString(KEY_DEVICE_USER_ID, userId)
            .putBoolean(KEY_AUTH_INVALIDATED, false)
            .putBoolean(KEY_DIGEST, digestEnabled)
        editor.putString(KEY_TOKEN_ENCRYPTED, encrypted).remove(KEY_TOKEN)
        check(editor.commit()) { "无法安全保存连接，请检查存储空间后重试" }
        cachedToken = token
        authenticationInvalidated = false
        mutableAuthenticationState.value = isPaired
    }

    /** A confirmed 401 locks business entry points while retaining offline files/outbox. */
    @Synchronized
    fun invalidateAuthentication(expectedToken: String? = null) {
        if (expectedToken != null && expectedToken != token) return
        authenticationInvalidated = true
        prefs.edit().putBoolean(KEY_AUTH_INVALIDATED, true).commit()
        mutableAuthenticationState.value = false
    }

    @Synchronized
    fun cacheAccountProfile(profile: AccountProfile) {
        require(profile.userId.isNullOrBlank() || profile.userId == deviceUserId) { "账号资料归属不一致" }
        val value = profile.copy(userId = profile.userId ?: deviceUserId)
        check(prefs.edit().putString(KEY_ACCOUNT_PROFILE, Json.encodeToString(value))
            .putString(KEY_ACCOUNT_PROFILE_SCOPE, localDataOwnerScope).commit()) { "个人资料尚未缓存在本机" }
        mutableAccountProfileRevision.value += 1
    }

    fun cachedAccountProfile(): AccountProfile? {
        if (prefs.getString(KEY_ACCOUNT_PROFILE_SCOPE, null) != localDataOwnerScope || localDataOwnerScope.isBlank()) return null
        return runCatching { Json { ignoreUnknownKeys = true }.decodeFromString<AccountProfile>(
            prefs.getString(KEY_ACCOUNT_PROFILE, null) ?: return null,
        ) }.getOrNull()?.takeIf { it.userId == deviceUserId }
    }

    fun applyDeviceInfo(kind: String, digestEnabled: Boolean) {
        prefs.edit()
            .putString(KEY_DEVICE_KIND, kind)
            .putBoolean(KEY_DIGEST, digestEnabled)
            .apply()
    }

    @Synchronized
    fun clearPairing() {
        cachedToken = ""
        prefs.edit()
            .remove(KEY_TOKEN)
            .remove(KEY_TOKEN_ENCRYPTED)
            .remove(KEY_DEVICE_ID)
            .remove(KEY_DEVICE_NAME)
            .remove(KEY_DEVICE_KIND)
            .remove(KEY_DEVICE_USER_ID)
            .remove(KEY_SOURCE_SYNC)
            .remove(KEY_CAPTURE_SINCE)
            .remove(KEY_CHAT_CAPTURE)
            .remove(KEY_BRIEFING_NOTIFIED)
            .apply()
        mutableAuthenticationState.value = false
        mutableAccountProfileRevision.value += 1
    }

    companion object {
        private const val KEY_SERVER_URL = "server_url"
        private const val KEY_TOKEN = "device_token"
        private const val KEY_TOKEN_ENCRYPTED = "device_token_encrypted"
        private const val KEY_DEVICE_ID = "device_id"
        private const val KEY_DEVICE_NAME = "device_name"
        private const val KEY_DEVICE_KIND = "device_kind"
        private const val KEY_DEVICE_USER_ID = "device_user_id"
        private const val KEY_LOCAL_DATA_OWNER_SCOPE = "local_data_owner_scope"
        private const val KEY_CHAT_CAPTURE = "chat_capture_enabled"
        private const val KEY_CAPTURE_SINCE = "capture_since_ms"
        private const val KEY_DIGEST = "todo_digest_enabled"
        private const val KEY_BRIEFING_ENABLED = "daily_briefing_enabled"
        private const val KEY_BRIEFING_TIME = "daily_briefing_time_minutes"
        private const val KEY_BRIEFING_NOTIFIED = "daily_briefing_notified_date"
        private const val KEY_URGENT = "todo_urgent_enabled"
        private const val KEY_UI_STYLE = "ui_style"
        private const val KEY_EXTRA_PACKAGES = "chat_extra_packages"
        private const val KEY_SOURCE_SYNC = "chat_source_sync_at"
        private const val KEY_LAST_UPLOAD_ERROR = "chat_last_upload_error"
        private const val KEY_LAST_UPLOAD_AT = "chat_last_upload_at"
        private const val KEY_AUTH_INVALIDATED = "authentication_invalidated"
        private const val KEY_ACCOUNT_PROFILE = "account_profile_cache"
        private const val KEY_ACCOUNT_PROFILE_SCOPE = "account_profile_cache_scope"

        fun normalizeUrl(raw: String): String {
            var url = raw.trim()
            if (url.isEmpty()) return ""
            if (!url.startsWith("http://") && !url.startsWith("https://")) {
                url = "https://$url"
            }
            return url.trimEnd('/')
        }
    }
}
