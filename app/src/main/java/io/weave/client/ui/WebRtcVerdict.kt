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
    /** No reflected address came back while the STUN rule is on: the block worked. */
    STUN_BLOCKED,
    /** A reflected address came back but there is no HTTPS exit to compare it with. */
    EXIT_UNKNOWN,
    /** Neither a reflected address nor a STUN block explains the result. */
    NO_PUBLIC_CANDIDATE,
    ;

    val leak: Boolean get() = this == HOST_EXPOSED || this == MISMATCH
    val clear: Boolean get() = this == MATCHES_EXIT || this == STUN_BLOCKED
}

internal data class WebRtcCrossCheck(
    val verdict: WebRtcVerdict,
    val exit: Set<String> = emptySet(),
    val reflected: Set<String> = emptySet(),
    val exposedHosts: Set<String> = emptySet(),
)

internal fun webRtcCrossCheck(
    result: BrowserPrivacyResult?,
    browserRunning: Boolean,
    exitAddresses: Collection<String?>,
    exitRunning: Boolean,
    stunBlocked: Boolean,
): WebRtcCrossCheck {
    if (browserRunning) return WebRtcCrossCheck(WebRtcVerdict.RUNNING)
    if (result == null) return WebRtcCrossCheck(WebRtcVerdict.NOT_TESTED)
    if (!result.webrtcSupported) return WebRtcCrossCheck(WebRtcVerdict.UNAVAILABLE)
    val exit = exitAddresses.mapNotNull { it?.let(IpAddressValidator::publicIpOrNull) }.toSet()
    fun publicOf(type: String) = result.candidates
        .filter { it.type.equals(type, ignoreCase = true) }
        .mapNotNull { IpAddressValidator.publicIpOrNull(it.address) }
        .toSet()
    val reflected = publicOf("srflx") + publicOf("prflx")
    // mDNS-obfuscated host candidates never parse; a parsed public one is the device's own address.
    val exposed = publicOf("host") - exit
    // A reflected address can be compared only with an exit address of the same family.
    val comparable = reflected.filter { address -> exit.any { it.isIpv6() == address.isIpv6() } }
    val verdict = when {
        exposed.isNotEmpty() -> WebRtcVerdict.HOST_EXPOSED
        reflected.isEmpty() && stunBlocked -> WebRtcVerdict.STUN_BLOCKED
        reflected.isEmpty() -> if (result.error != null) WebRtcVerdict.UNAVAILABLE else WebRtcVerdict.NO_PUBLIC_CANDIDATE
        exitRunning -> WebRtcVerdict.RUNNING
        comparable.isEmpty() -> WebRtcVerdict.EXIT_UNKNOWN
        comparable.all(exit::contains) -> WebRtcVerdict.MATCHES_EXIT
        else -> WebRtcVerdict.MISMATCH
    }
    return WebRtcCrossCheck(verdict, exit, reflected, exposed)
}

private fun String.isIpv6(): Boolean = ':' in this
