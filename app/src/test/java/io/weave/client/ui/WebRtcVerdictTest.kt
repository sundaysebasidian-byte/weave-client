package io.weave.client.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WebRtcVerdictTest {
    private fun result(vararg candidates: Pair<String, String>, supported: Boolean = true, error: String? = null) =
        BrowserPrivacyResult(
            userAgent = "", platform = "", languages = "", timezone = "", screen = "", hardware = "",
            clientHints = "", privacySignals = "", canvasHash = "", webGl = "",
            webrtcSupported = supported,
            candidates = candidates.map { (type, address) -> BrowserIceCandidate(type, "udp", address) },
            error = error,
        )

    private fun verdict(
        result: BrowserPrivacyResult?,
        exit: List<String?> = listOf("1.1.1.1"),
        browserRunning: Boolean = false,
        exitRunning: Boolean = false,
    ) = webRtcCrossCheck(result, browserRunning, exit, exitRunning).verdict

    @Test fun `reflected address equal to the exit is clear`() {
        val v = verdict(result("srflx" to "1.1.1.1", "host" to "192.168.1.5"))
        assertEquals(WebRtcVerdict.MATCHES_EXIT, v)
        assertTrue(v.clear)
    }

    @Test fun `reflected address other than the exit is a leak`() {
        val v = verdict(result("srflx" to "8.8.8.8"))
        assertEquals(WebRtcVerdict.MISMATCH, v)
        assertTrue(v.leak)
    }

    @Test fun `public host candidate is exposed even without STUN`() {
        assertEquals(WebRtcVerdict.HOST_EXPOSED, verdict(result("host" to "9.9.9.9", "srflx" to "1.1.1.1")))
    }

    @Test fun `public host candidate equal to the exit is not a leak`() {
        assertEquals(WebRtcVerdict.MATCHES_EXIT, verdict(result("host" to "1.1.1.1", "srflx" to "1.1.1.1")))
    }

    @Test fun `mdns and private host candidates are ignored`() {
        assertEquals(
            WebRtcVerdict.NO_PUBLIC_CANDIDATE,
            verdict(result("host" to "3f2a9c1e-1234-4abc-9def-0123456789ab.local", "host" to "10.0.0.2")),
        )
    }

    @Test fun `no reflected address is inconclusive`() {
        val v = verdict(result("host" to "10.0.0.2"))
        assertEquals(WebRtcVerdict.NO_PUBLIC_CANDIDATE, v)
        assertFalse(v.clear)
    }

    @Test fun `ipv6 reflection is not compared with an ipv4 only exit`() {
        assertEquals(WebRtcVerdict.EXIT_UNKNOWN, verdict(result("srflx" to "2606:4700:4700::1111")))
    }

    @Test fun `one family cannot clear an unmatched family`() {
        val v = verdict(result("srflx" to "1.1.1.1", "srflx" to "2606:4700:4700::1001"))
        assertEquals(WebRtcVerdict.EXIT_UNKNOWN, v)
    }

    @Test fun `missing exit gives no verdict`() {
        assertEquals(WebRtcVerdict.EXIT_UNKNOWN, verdict(result("srflx" to "8.8.8.8"), exit = listOf(null)))
    }

    @Test fun `failed or partial sample is not clear`() {
        assertEquals(WebRtcVerdict.UNAVAILABLE, verdict(result("srflx" to "1.1.1.1", error = "timeout")))
        assertEquals(WebRtcVerdict.EXIT_UNKNOWN, verdict(result("host" to "9.9.9.9"), exit = emptyList()))
        assertEquals(WebRtcVerdict.NO_PUBLIC_CANDIDATE, verdict(result("host" to "1.1.1.1")))
        assertFalse(verdict(result("host" to "1.1.1.1")).clear)
    }

    @Test fun `running states and unsupported webview`() {
        assertEquals(WebRtcVerdict.RUNNING, verdict(result(), browserRunning = true))
        assertEquals(WebRtcVerdict.NOT_TESTED, verdict(null))
        assertEquals(WebRtcVerdict.UNAVAILABLE, verdict(result(supported = false)))
        assertEquals(WebRtcVerdict.UNAVAILABLE, verdict(result(error = "timeout")))
        assertEquals(WebRtcVerdict.RUNNING, verdict(result("srflx" to "8.8.8.8"), exitRunning = true))
        assertFalse(WebRtcVerdict.EXIT_UNKNOWN.leak || WebRtcVerdict.EXIT_UNKNOWN.clear)
    }

    @Test fun `no public address after asking a STUN server is a clear result`() {
        val asked = result("host" to "10.0.0.2").copy(stunAsked = true)
        assertEquals(WebRtcVerdict.HIDDEN, verdict(asked))
        assertTrue(verdict(asked).clear)
        assertEquals(WebRtcVerdict.UNAVAILABLE, verdict(asked.copy(webrtcSupported = false)))
        assertEquals(WebRtcVerdict.HOST_EXPOSED, verdict(result("host" to "9.9.9.9").copy(stunAsked = true)))
    }
}
