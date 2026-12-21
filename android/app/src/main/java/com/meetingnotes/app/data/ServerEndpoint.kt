package com.meetingnotes.app.data

import java.net.URI

/** Resolves the transport address without changing the address used for local ownership. */
object ServerEndpoint {
    private const val LEGACY_HOST = "meeting-server.taile31a22.ts.net"
    private const val PUBLIC_ENDPOINT = "https://lingxuapp.asia/meeting"

    fun resolve(storedUrl: String, configuredUrl: String): String {
        if (configuredUrl != PUBLIC_ENDPOINT) return storedUrl
        val stored = runCatching { URI(storedUrl) }.getOrNull() ?: return storedUrl
        val authority = stored.rawAuthority ?: return storedUrl
        val trustedAuthority = authority.equals(LEGACY_HOST, ignoreCase = true) ||
            authority.equals("$LEGACY_HOST:443", ignoreCase = true)
        return if (stored.scheme.equals("https", ignoreCase = true) && trustedAuthority &&
            stored.rawUserInfo == null && stored.rawQuery == null && stored.rawFragment == null &&
            stored.rawPath.orEmpty() in setOf("", "/")
        ) PUBLIC_ENDPOINT else storedUrl
    }
}
