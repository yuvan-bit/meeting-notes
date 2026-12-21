package com.meetingnotes.app.data

import org.junit.Assert.assertEquals
import org.junit.Test

class ServerEndpointTest {
    private val publicEndpoint = "https://lingxuapp.asia/meeting"
    private val legacyHost = "meeting-server.taile31a22.ts.net"

    @Test fun routesOnlyTheKnownHttpsOriginToTheConfiguredPublicDeployment() {
        listOf(
            "https://$legacyHost",
            "https://$legacyHost/",
            "https://$legacyHost:443",
            "https://$legacyHost:443/",
            "https://MEETING-SERVER.TAILE31A22.TS.NET/",
            "HTTPS://MEETING-SERVER.TAILE31A22.TS.NET:443/",
        ).forEach { stored ->
            assertEquals(stored, publicEndpoint, ServerEndpoint.resolve(stored, publicEndpoint))
        }
    }

    @Test fun keepsUntrustedOrAmbiguousStoredAddressesUnchanged() {
        listOf(
            "",
            "not a URL",
            "http://$legacyHost",
            "http://$legacyHost:443/",
            "https://other.taile31a22.ts.net",
            "https://$legacyHost.evil.invalid",
            "https://evil$legacyHost",
            "https://$legacyHost.",
            "https://$legacyHost:80",
            "https://$legacyHost:8443",
            "https://$legacyHost:",
            "https://$legacyHost:0443",
            "https://$legacyHost/meeting",
            "https://$legacyHost//",
            "https://$legacyHost/./",
            "https://$legacyHost/../",
            "https://$legacyHost/%2f",
            "https://$legacyHost/%2e",
            "https://meeting-server%2etaile31a22.ts.net/",
            "https://$legacyHost?",
            "https://$legacyHost/?next=meeting",
            "https://$legacyHost#",
            "https://$legacyHost/#meeting",
            "https://user@$legacyHost",
            "https://user:password@$legacyHost",
            "https://@$legacyHost",
            "https://$legacyHost@evil.invalid",
            " https://$legacyHost",
            "https://$legacyHost/ ",
            publicEndpoint,
            "https://lingxuapp.asia/another",
        ).forEach { stored ->
            assertEquals(stored, stored, ServerEndpoint.resolve(stored, publicEndpoint))
        }
    }

    @Test fun doesNotRouteWhenTheBuildDoesNotSelectTheExactTrustedEndpoint() {
        listOf(
            "",
            "https://another.invalid/meeting",
            "http://lingxuapp.asia/meeting",
            "https://lingxuapp.asia",
            "https://lingxuapp.asia/other",
            "https://lingxuapp.asia/meeting/",
            "https://lingxuapp.asia:443/meeting",
            "https://lingxuapp.asia/meeting?next=other",
            "https://lingxuapp.asia/meeting#other",
            "https://user@lingxuapp.asia/meeting",
            "https://lingxuapp.asia/%6deeting",
            "https://lingxuapp.asia.evil.invalid/meeting",
        ).forEach { configured ->
            val stored = "https://$legacyHost/"
            assertEquals(configured, stored, ServerEndpoint.resolve(stored, configured))
        }
    }
}
