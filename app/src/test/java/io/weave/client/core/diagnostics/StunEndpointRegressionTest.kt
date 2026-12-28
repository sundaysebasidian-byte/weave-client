package io.weave.client.core.diagnostics

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class StunEndpointRegressionTest {
    @Test fun pastedUrlDecorationsCannotSilentlyRedirectAProbeOrChooseWrongPort() {
        for (bad in listOf(
            "stun:stun.example?ignored:123",
            "stun.example#note:123",
            "stun:user@stun.example",
            "stun.example:3478?transport=udp",
            "stun:[2001:db8::1]#port:5349",
            "stun.example?",
            "stun.example#",
        )) assertNull(bad, MeasureEndpoints.stunServer(bad))
    }

    @Test fun supportedHostAndPortShapesStillUseExactlyTheSameEndpoint() {
        val cases = mapOf(
            "stun.example" to "stun.example:3478",
            " stun:stun.example:19302 " to "stun.example:19302",
            "192.0.2.8" to "192.0.2.8:3478",
            "192.0.2.8:65535" to "192.0.2.8:65535",
            "[2001:db8::1]" to "[2001:db8::1]:3478",
            "2001:db8::1" to "[2001:db8::1]:3478",
            "stun:[2001:db8::1]:5349" to "[2001:db8::1]:5349",
            "stun:例子.测试" to "xn--fsqu00a.xn--0zwm56d:3478",
        )
        for ((raw, expected) in cases) assertEquals(raw, expected, MeasureEndpoints.stunServer(raw))
        for (bad in listOf("", "https://stun.example", "stun.example/path",
            "stun.example:0", "stun.example:65536", "[2001:db8::1]wrong")) {
            assertNull(bad, MeasureEndpoints.stunServer(bad))
        }
    }

    @Test fun generalDiagnosisCanStillAcceptPastedWebUrl() {
        assertEquals(DiagnosisTarget("stun.example",8443),
            DiagnosisTarget.parse("https://user:pw@stun.example:8443/path?a=b#fragment"))
    }
}
