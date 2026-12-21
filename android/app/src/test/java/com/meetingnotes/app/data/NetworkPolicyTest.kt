package com.meetingnotes.app.data

import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class NetworkPolicyTest {
    @Test fun acceptsHttpsOriginsAndPlainDeploymentPrefixes() {
        listOf(
            "https://synthetic.invalid",
            "https://synthetic.invalid/",
            "https://synthetic.invalid/meeting",
            "https://synthetic.invalid:8443/meeting/v1_test-2/",
        ).forEach { assertNull(it, NetworkPolicy.validate(it)) }
    }

    @Test fun rejectsPathAmbiguityCredentialsAndUnexpectedUrlComponents() {
        listOf(
            "https://synthetic.invalid/meeting/../private",
            "https://synthetic.invalid/meeting/./private",
            "https://synthetic.invalid/meeting/%2Fprivate",
            "https://synthetic.invalid/meeting/%5cprivate",
            "https://synthetic.invalid/meeting/%2e%2e/private",
            "https://synthetic.invalid/meeting/%252fprivate",
            "https://synthetic.invalid/meeting//private",
            "https://synthetic.invalid/meeting;private",
            "https://synthetic.invalid/meeting?next=/private",
            "https://synthetic.invalid/meeting#private",
            "https://user:password@synthetic.invalid/meeting",
            "https://synthetic.invalid:65536/meeting",
        ).forEach { assertNotNull(it, NetworkPolicy.validate(it)) }
    }
}
