package io.weave.client.core.diagnostics

import java.io.IOException
import java.net.SocketTimeoutException
import javax.net.ssl.SSLException
import javax.net.ssl.SSLHandshakeException
import javax.net.ssl.SSLParameters
import javax.net.ssl.SSLPeerUnverifiedException
import javax.net.ssl.SSLSession
import javax.net.ssl.SSLSocket
import javax.net.ssl.HandshakeCompletedListener
import org.junit.Assert.*
import org.junit.Test

class DnsOverTlsPeerTest {
    @Test fun hostnameVerificationIsArmedBeforeHandshakeWithoutReplacingOtherParameters() {
        val socket = RecordingSocket()
        assertEquals(true, authenticateDnsOverTlsPeer(socket))
        assertEquals("HTTPS", socket.algorithmAtHandshake)
        assertArrayEquals(arrayOf("TLSv1.2"), socket.parameters.protocols)
        assertEquals(1, socket.handshakes)
    }

    @Test fun wrongOrUnverifiedPeerCannotBeReportedAsOpenOrSafelyBlocked() {
        for (failure in listOf(SSLHandshakeException("fixture wrong name"),
            SSLPeerUnverifiedException("fixture missing verified peer"), SSLException("fixture TLS alert"))) {
            val socket = RecordingSocket(failure)
            assertNull(authenticateDnsOverTlsPeer(socket))
            assertEquals(1, socket.handshakes)
        }
    }

    @Test fun socketIoFailureRetainsExistingBlockedObservation() {
        for (failure in listOf(IOException("fixture socket closed"), SocketTimeoutException("fixture timeout"))) {
            val socket = RecordingSocket(failure)
            assertEquals(false, authenticateDnsOverTlsPeer(socket))
            assertEquals(1, socket.handshakes)
        }
    }

    private class RecordingSocket(private val failure: IOException? = null) : SSLSocket() {
        private var stored = SSLParameters().apply { protocols = arrayOf("TLSv1.2") }
        val parameters get() = stored
        var algorithmAtHandshake: String? = null
        var handshakes = 0
        override fun getSSLParameters() = stored
        override fun setSSLParameters(params: SSLParameters) { stored = params }
        override fun startHandshake() {
            handshakes++
            algorithmAtHandshake = stored.endpointIdentificationAlgorithm
            failure?.let { throw it }
        }
        override fun getSupportedCipherSuites() = emptyArray<String>()
        override fun getEnabledCipherSuites() = emptyArray<String>()
        override fun setEnabledCipherSuites(suites: Array<out String>?) = Unit
        override fun getSupportedProtocols() = emptyArray<String>()
        override fun getEnabledProtocols() = emptyArray<String>()
        override fun setEnabledProtocols(protocols: Array<out String>?) = Unit
        override fun getSession(): SSLSession = error("not used")
        override fun addHandshakeCompletedListener(listener: HandshakeCompletedListener?) = Unit
        override fun removeHandshakeCompletedListener(listener: HandshakeCompletedListener?) = Unit
        override fun setUseClientMode(mode: Boolean) = Unit
        override fun getUseClientMode() = true
        override fun setNeedClientAuth(need: Boolean) = Unit
        override fun getNeedClientAuth() = false
        override fun setWantClientAuth(want: Boolean) = Unit
        override fun getWantClientAuth() = false
        override fun setEnableSessionCreation(flag: Boolean) = Unit
        override fun getEnableSessionCreation() = false
    }
}
