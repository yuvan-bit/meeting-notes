package com.meetingnotes.app.data

import android.content.Context

class SettingsStore(context: Context) {

    private val prefs =
        context.applicationContext.getSharedPreferences("meeting_settings", Context.MODE_PRIVATE)

    @Volatile
    private var cachedToken: String? = null

    var serverUrl: String
        get() = prefs.getString(KEY_SERVER_URL, "").orEmpty()
        set(value) {
            prefs.edit().putString(KEY_SERVER_URL, normalizeUrl(value)).apply()
        }

    var token: String
        get() {
            cachedToken?.let { return it }
            val encrypted = prefs.getString(KEY_TOKEN_ENCRYPTED, "").orEmpty()
            if (encrypted.isNotBlank()) {
                TokenCipher.decrypt(encrypted)?.let {
                    cachedToken = it
                    return it
                }
            }
            val legacy = prefs.getString(KEY_TOKEN, "").orEmpty()
            if (legacy.isNotBlank()) {
                val migrated = TokenCipher.encrypt(legacy)
                if (migrated != null) {
                    prefs.edit()
                        .putString(KEY_TOKEN_ENCRYPTED, migrated)
                        .remove(KEY_TOKEN)
                        .apply()
                }
                cachedToken = legacy
                return legacy
            }
            cachedToken = ""
            return ""
        }
        private set(value) {
            cachedToken = value
            val encrypted = TokenCipher.encrypt(value)
            val editor = prefs.edit()
            if (encrypted != null) {
                editor.putString(KEY_TOKEN_ENCRYPTED, encrypted).remove(KEY_TOKEN)
            } else {
                editor.putString(KEY_TOKEN, value)
            }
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
        if (chatCaptureEnabled && !prefs.contains(KEY_CAPTURE_SINCE)) {
            prefs.edit().putLong(KEY_CAPTURE_SINCE, System.currentTimeMillis()).apply()
        }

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
        get() = serverUrl.isNotBlank() && token.isNotBlank()

    fun savePairing(
        serverUrl: String,
        token: String,
        deviceId: String,
        deviceName: String,
        deviceKind: String = "main",
        digestEnabled: Boolean = true,
    ) {
        cachedToken = token
        val encrypted = TokenCipher.encrypt(token)
        val editor = prefs.edit()
            .putString(KEY_SERVER_URL, normalizeUrl(serverUrl))
            .putString(KEY_DEVICE_ID, deviceId)
            .putString(KEY_DEVICE_NAME, deviceName)
            .putString(KEY_DEVICE_KIND, deviceKind)
            .putBoolean(KEY_DIGEST, digestEnabled)
        if (encrypted != null) {
            editor.putString(KEY_TOKEN_ENCRYPTED, encrypted).remove(KEY_TOKEN)
        } else {
            editor.putString(KEY_TOKEN, token)
        }
        editor.apply()
    }

    fun applyDeviceInfo(kind: String, digestEnabled: Boolean) {
        prefs.edit()
            .putString(KEY_DEVICE_KIND, kind)
            .putBoolean(KEY_DIGEST, digestEnabled)
            .apply()
    }

    fun clearPairing() {
        cachedToken = ""
        prefs.edit()
            .remove(KEY_TOKEN)
            .remove(KEY_TOKEN_ENCRYPTED)
            .remove(KEY_DEVICE_ID)
            .remove(KEY_DEVICE_NAME)
            .remove(KEY_DEVICE_KIND)
            .remove(KEY_SOURCE_SYNC)
            .remove(KEY_CAPTURE_SINCE)
            .remove(KEY_CHAT_CAPTURE)
            .apply()
    }

    companion object {
        private const val KEY_SERVER_URL = "server_url"
        private const val KEY_TOKEN = "device_token"
        private const val KEY_TOKEN_ENCRYPTED = "device_token_encrypted"
        private const val KEY_DEVICE_ID = "device_id"
        private const val KEY_DEVICE_NAME = "device_name"
        private const val KEY_DEVICE_KIND = "device_kind"
        private const val KEY_CHAT_CAPTURE = "chat_capture_enabled"
        private const val KEY_CAPTURE_SINCE = "capture_since_ms"
        private const val KEY_DIGEST = "todo_digest_enabled"
        private const val KEY_URGENT = "todo_urgent_enabled"
        private const val KEY_EXTRA_PACKAGES = "chat_extra_packages"
        private const val KEY_SOURCE_SYNC = "chat_source_sync_at"
        private const val KEY_LAST_UPLOAD_ERROR = "chat_last_upload_error"
        private const val KEY_LAST_UPLOAD_AT = "chat_last_upload_at"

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
