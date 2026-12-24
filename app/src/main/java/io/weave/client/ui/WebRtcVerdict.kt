package io.weave.client.ui

import io.weave.client.core.ipquality.IpAddressValidator

/** What the WebView's ICE candidates say about WebRTC exposure, compared with the HTTPS exit. */
internal enum class WebRtcVerdict {
    NOT_TESTED,
    RUNNING,
    /** The probe failed or the WebView has no RTCPeerConnection. */
    UNAVAILABLE,
    /** A host candidate carries a public address that is not the proxy exit. */
    HOST_EXPOSED,
    /** The STUN-reflected address differs from the HTTPS exit. */
    MISMATCH,
    MATCHES_EXIT,
    /** There is no comparable current HTTPS exit for one or more candidates. */
    EXIT_UNKNOWN,
    /** No public candidate was observed; this is not proof that traffic was blocked. */
    NO_PUBLIC_CANDIDATE,
    /** The page asked a STUN server and still got no public address. */
    HIDDEN,
    ;

    val leak: Boolean get() = this == HOST_EXPOSED || this == MISMATCH
    val clear: Boolean get() = this == MATCHES_EXIT || this == HIDDEN
}

internal data class WebRtcCrossCheck(
    val verdict: WebRtcVerdict,
    val exit: Set<String> = emptySet(),
    val reflected: Set<String> = emptySet(),
    val exposedHosts: Set<String> = emptySet(),
    val unmatchedHosts: Set<String> = emptySet(),
)

internal fun webRtcCrossCheck(
    result: BrowserPrivacyResult?,
    browserRunning: Boolean,
    exitAddresses: Collection<String?>,
    exitRunning: Boolean,
): WebRtcCrossCheck {
    if (browserRunning) return WebRtcCrossCheck(WebRtcVerdict.RUNNING)
    if (result == null) return WebRtcCrossCheck(WebRtcVerdict.NOT_TESTED)
    if (!result.webrtcSupported || result.error != null) return WebRtcCrossCheck(WebRtcVerdict.UNAVAILABLE)
    val exit = exitAddresses.mapNotNull { it?.let(IpAddressValidator::publicIpOrNull) }.toSet()
    fun publicOf(type: String) = result.candidates
        .filter { it.type.equals(type, ignoreCase = true) }
        .mapNotNull { IpAddressValidator.publicIpOrNull(it.address) }
        .toSet()
    val reflected = publicOf("srflx") + publicOf("prflx")
    val hosts = publicOf("host")
    fun comparable(address: String) = exit.any { it.isIpv6() == address.isIpv6() }
    val exposed = hosts.filter { comparable(it) && it !in exit }.toSet()
    val unmatchedHosts = hosts.filter { !comparable(it) }.toSet()
    val verdict = when {
        hosts.isEmpty() && reflected.isEmpty() -> if (result.stunAsked) WebRtcVerdict.HIDDEN else WebRtcVerdict.NO_PUBLIC_CANDIDATE
        exitRunning -> WebRtcVerdict.RUNNING
        exposed.isNotEmpty() -> WebRtcVerdict.HOST_EXPOSED
        reflected.any { comparable(it) && it !in exit } -> WebRtcVerdict.MISMATCH
        (hosts + reflected).any { !comparable(it) } -> WebRtcVerdict.EXIT_UNKNOWN
        // A local host-only sample cannot prove that the WebRTC exit matches HTTPS.
        reflected.isEmpty() -> WebRtcVerdict.NO_PUBLIC_CANDIDATE
        else -> WebRtcVerdict.MATCHES_EXIT
    }
    return WebRtcCrossCheck(verdict, exit, reflected, exposed, unmatchedHosts)
}

private fun String.isIpv6(): Boolean = ':' in this

internal fun IpQualityProbeState.webRtcExitAddresses(): List<String?> =
    report?.takeUnless { stale || error != null || running }
        ?.let { listOf(it.ipv4, it.ipv6, it.metadata?.ip) }.orEmpty()
