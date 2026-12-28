package io.weave.client.core.diagnostics

import java.io.IOException
import javax.net.ssl.SSLException
import javax.net.ssl.SSLSocket

/** A chain that is trusted for another name does not prove the requested DNS-over-TLS peer. */
internal fun authenticateDnsOverTlsPeer(socket: SSLSocket): Boolean? = try {
    val parameters = socket.sslParameters
    parameters.endpointIdentificationAlgorithm = "HTTPS"
    socket.sslParameters = parameters
    socket.startHandshake()
    true
} catch (_: SSLException) {
    // A failed TLS identity or protocol handshake is inconclusive, not proof of DNS blocking.
    null
} catch (_: IOException) {
    false
}
