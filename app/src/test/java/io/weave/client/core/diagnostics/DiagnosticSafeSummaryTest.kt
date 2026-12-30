package io.weave.client.core.diagnostics

import io.weave.client.core.ipquality.IpQualityReport
import org.junit.Assert.*
import org.junit.Test

class DiagnosticSafeSummaryTest {
    @Test fun `export uses structured fields never raw private values`() {
        val local = PrivacyObservationReport(1, listOf(PrivacyObservation("private-id", "private-name", ObservatoryState.ATTENTION, "private-dns")))
        val ip = IpQualityReport(1, "8.8.8.8", "2606:4700::1111", null, emptyList(), emptyList(), 1, 2, 25)
        val endpoint = CommonEndpointProbe.COMMON_ENDPOINTS.first().copy(label = "private-label", host = "private-host", url = "https://private-url/?token=secret")
        val sites = CommonEndpointReport(1, listOf(CommonEndpointResult(endpoint, CommonEndpointState.ATTENTION, 12, null, "private-password", EndpointFailure.DNS)), 20)
        val text = DiagnosticSafeSummary.build("alpha82", local, ip, sites, true, true, 2, true, 37)
        assertTrue(text.contains("dns_answer=true; dns_ms=37"))
        assertTrue(text.contains("failure=DNS"))
        assertTrue(text.contains("historical=true"))
        assertTrue(text.contains("ice_candidates=2"))
        listOf("private", "8.8.8.8", "2606:4700", "secret").forEach { assertFalse(text.contains(it)) }
    }

    @Test fun `missing evidence is not reported as measured and version is bounded`() {
        val text = DiagnosticSafeSummary.build("https://secret.example/", PrivacyObservationReport(0, emptyList()), null, null, false, false, -1)
        assertTrue(text.contains("app=unknown"))
        assertTrue(text.contains("ip_measured=false"))
        assertTrue(text.contains("browser_measured=false; ice_candidates=0"))
        assertTrue(text.contains("dns_answer=unknown; dns_ms=unknown"))
        assertFalse(text.contains("secret.example"))
    }

    @Test fun `summary explains individual local evidence without sharing labels or details`() {
        val checks = listOf(
            PrivacyObservation("vpn", "SECRET_TITLE", ObservatoryState.VERIFIED, "SECRET_DETAIL"),
            PrivacyObservation("dns", "SECRET_DNS", ObservatoryState.CONFIGURED, "SECRET_HOST"),
            PrivacyObservation("kill-switch", "SECRET_SETTING", ObservatoryState.UNKNOWN, "SECRET_CONFIG"),
            PrivacyObservation("ipv6", "SECRET_IP", ObservatoryState.NOT_TESTED, "SECRET_ADDRESS"),
            PrivacyObservation("direct", "SECRET_DIRECT", ObservatoryState.ATTENTION, "SECRET_APP"),
            PrivacyObservation("dns-filter", "SECRET_FILTER", ObservatoryState.VERIFIED, "SECRET_ONE"),
            PrivacyObservation("dns-filter", "SECRET_FILTER", ObservatoryState.ATTENTION, "SECRET_TWO"),
            PrivacyObservation("webrtc", "SECRET_WEBRTC", ObservatoryState.CONFIGURED, "SECRET_CANDIDATE"),
            PrivacyObservation("webrtc", "SECRET_WEBRTC", ObservatoryState.CONFIGURED, "SECRET_CANDIDATE"),
            PrivacyObservation("SECRET_UNKNOWN_ID", "SECRET_UNKNOWN_TITLE", ObservatoryState.VERIFIED, "SECRET_UNKNOWN_DETAIL"),
        )
        val text = DiagnosticSafeSummary.build("0.8.39", PrivacyObservationReport(1, checks.reversed()),
            null, null, false, false, 0, webrtcVerdict = "SECRET_VERDICT")
        assertEquals(listOf(
            "local.vpn=VERIFIED", "local.configuration=ABSENT", "local.retained=ABSENT",
            "local.kill-switch=UNKNOWN", "local.dns=CONFIGURED", "local.dns-leak-guard=ABSENT",
            "local.dns-filter=AMBIGUOUS", "local.ipv6=NOT_TESTED", "local.webrtc=AMBIGUOUS",
            "local.direct=ATTENTION",
        ), text.lineSequence().filter { it.startsWith("local.") }.toList())
        assertTrue(text.contains("webrtc=unknown"))
        assertFalse(text.contains("SECRET"))
    }

    @Test fun `every known browser verdict survives the fixed allowlist`() {
        val local = PrivacyObservationReport(0, emptyList())
        listOf("NOT_TESTED", "RUNNING", "UNAVAILABLE", "HOST_EXPOSED", "MISMATCH", "MATCHES_EXIT",
            "EXIT_UNKNOWN", "NO_PUBLIC_CANDIDATE", "HIDDEN").forEach { verdict ->
            val text = DiagnosticSafeSummary.build("0.8.39", local, null, null, false, true, 0, webrtcVerdict = verdict)
            assertTrue(text.contains("webrtc=$verdict\n"))
            assertFalse(text.contains("local.vpn=VERIFIED"))
        }
    }

    @Test fun `unknown uppercase strings cannot enter the browser verdict field`() {
        val text = DiagnosticSafeSummary.build("0.8.39", PrivacyObservationReport(0, emptyList()),
            null, null, false, false, 0, webrtcVerdict = "PRIVATE_ADDRESS")
        assertTrue(text.contains("webrtc=unknown"))
        assertFalse(text.contains("PRIVATE_ADDRESS"))
    }
}
