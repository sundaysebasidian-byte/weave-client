package io.weave.client.core.diagnostics

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import io.weave.client.core.engine.MihomoTunDefaults
import io.weave.client.core.ipquality.IpAddressValidator
import io.weave.client.domain.Ipv6Mode
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.HttpURLConnection
import java.net.URL
import java.security.KeyStore
import java.security.SecureRandom
import java.security.cert.X509Certificate
import javax.net.ssl.SSLSocketFactory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope

/**
 * Tries to leak on purpose, the way other apps could, and reports what came of it. Runs only when the
 * user starts it. To know which address must stay hidden, it asks a STUN server once outside the tunnel.
 */
internal class LeakProbe(private val context: Context, private val tunnel: DiagnosticNetwork, private val mode: Ipv6Mode) {
    suspend fun run(): LeakReport = coroutineScope {
        val ipv4 = async(Dispatchers.IO) { path(IPV4_TARGET) }
        val ipv6 = async(Dispatchers.IO) { path(IPV6_TARGET) }
        val exits = listOf("https://api4.ipify.org", "https://api6.ipify.org").map { url -> async(Dispatchers.IO) { exit(url) } }
        val own = async(Dispatchers.IO) { ownAddresses() }
        val plain = async(Dispatchers.IO) { plainDns() }
        val resolver = async(Dispatchers.IO) { resolver() }
        val dot = async(Dispatchers.IO) { dnsOverTls() }
        val stun = async(Dispatchers.IO) { stun(null) }
        val certificates = async(Dispatchers.IO) { addedCertificates() }
        LeakReport.of(LeakEvidence(
            ipv4.await(), ipv6.await(), exits.awaitAll().filterNotNull().toSet(), own.await(), plain.await(),
            resolver.await(), dot.await(), stun.await(), certificates.await(),
        ))
    }

    /** Connecting a UDP socket sends nothing, but the system already picks the route and the source address. */
    private fun path(target: String): LeakPath = try {
        DatagramSocket().use { socket ->
            socket.connect(InetAddress.getByName(target), 443)
            val source = socket.localAddress
            when {
                source.isAnyLocalAddress || source.isLoopbackAddress -> LeakPath.NONE
                MihomoTunDefaults.addresses(mode).any { InetAddress.getByName(it.gateway) == source } -> LeakPath.TUNNEL
                else -> LeakPath.OUTSIDE
            }
        }
    } catch (_: IOException) {
        LeakPath.NONE
    } catch (_: RuntimeException) {
        LeakPath.NONE // some versions wrap an unreachable network in an unchecked exception
    }

    private suspend fun exit(url: String): String? = try {
        diagnosticRequest(TIMEOUT_MS, open = { tunnel.open(URL(url)) as HttpURLConnection }) {
            connectTimeout = TIMEOUT_MS
            readTimeout = TIMEOUT_MS
            instanceFollowRedirects = false
            val body = ByteArray(64)
            val size = if (responseCode == 200) inputStream.use { it.read(body) } else 0
            String(body, 0, size.coerceAtLeast(0), Charsets.US_ASCII).trim()
        }.let(IpAddressValidator::publicIpOrNull)
    } catch (_: IOException) {
        null
    } catch (_: DiagnosticBusyException) {
        null
    }

    @Suppress("DEPRECATION")
    private fun ownAddresses(): Set<String> {
        val manager = context.getSystemService(ConnectivityManager::class.java)
        val links = try {
            manager?.allNetworks.orEmpty()
                .filter { manager?.getNetworkCapabilities(it)?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == false }
                .flatMap { manager?.getLinkProperties(it)?.linkAddresses.orEmpty() }
                .mapNotNull { it.address.hostAddress?.let(IpAddressValidator::publicIpOrNull) }
        } catch (_: SecurityException) {
            emptyList()
        }
        val reflected = DiagnosticNetwork.capturePhysical(context)?.let(::stun)
        return links.toSet() + setOfNotNull(reflected)
    }

    /**
     * Asks an address reserved for documentation, where no server can exist. An answer therefore
     * proves that Weave catches plain DNS whatever server an app picks, and no question leaves the phone.
     */
    private fun plainDns(): Boolean {
        val target = if (mode.ipv4Enabled) "192.0.2.53" else "2001:db8::53"
        repeat(2) {
            if (exchange(null, InetAddress.getByName(target), 53, DnsMessage.empty(), DnsMessage::answers) != null) return true
        }
        return false
    }

    private fun resolver(): List<String> {
        val server = InetAddress.getByName(MihomoTunDefaults.addresses(mode).first().dns)
        repeat(2) {
            val question = DnsMessage.text(RESOLVER_NAME)
            exchange(null, server, 53, question, DnsMessage::answers)?.let { return DnsMessage.texts(it) }
        }
        return emptyList()
    }

    private fun dnsOverTls(): Boolean? = try {
        val target = if (mode.ipv4Enabled) "1.1.1.1" else "2606:4700:4700::1111"
        tunnel.socket().use { plain ->
            plain.connect(InetSocketAddress(InetAddress.getByName(target), 853), TIMEOUT_MS)
            plain.soTimeout = TIMEOUT_MS
            (SSLSocketFactory.getDefault() as SSLSocketFactory).createSocket(plain, "one.one.one.one", 853, true).use {
                (it as javax.net.ssl.SSLSocket).startHandshake()
                true
            }
        }
    } catch (_: javax.net.ssl.SSLPeerUnverifiedException) {
        null
    } catch (_: IOException) {
        false
    }

    /** The address a STUN server sees, through [network] or, when null, wherever an ordinary app would end up. */
    private fun stun(network: DiagnosticNetwork?): String? {
        for ((host, port) in STUN_SERVERS) {
            val address = try {
                (if (network == null) InetAddress.getAllByName(host) else network.resolve(host))
                    .let { all -> all.firstOrNull { it.address.size == 4 } ?: all.first() }
            } catch (_: IOException) {
                continue
            }
            val question = StunMessage.question()
            exchange(network, address, port, question, StunMessage::answers)
                ?.let(StunMessage::address)?.let(IpAddressValidator::publicIpOrNull)?.let { return it }
        }
        return null
    }

    private fun exchange(
        network: DiagnosticNetwork?, server: InetAddress, port: Int, question: ByteArray,
        accept: (ByteArray, ByteArray) -> Boolean,
    ): ByteArray? = try {
        DatagramSocket().use { socket ->
            network?.bind(socket)
            socket.soTimeout = EXCHANGE_MS
            socket.connect(server, port)
            socket.send(DatagramPacket(question, question.size))
            val packet = DatagramPacket(ByteArray(2048), 2048)
            socket.receive(packet)
            packet.data.copyOf(packet.length).takeIf { accept(question, it) }
        }
    } catch (_: IOException) {
        null
    } catch (_: RuntimeException) {
        null
    }

    /** Certificate authorities somebody added to this phone can read the HTTPS traffic of apps that trust them. */
    private fun addedCertificates(): List<String>? = try {
        val store = KeyStore.getInstance("AndroidCAStore").apply { load(null) }
        store.aliases().toList().filter { it.startsWith("user:") }.take(8).map { alias ->
            val name = (store.getCertificate(alias) as? X509Certificate)?.subjectX500Principal?.name.orEmpty()
            (Regex("(?:^|,)(?:CN|O)=([^,]+)").find(name)?.groupValues?.get(1) ?: name).take(80)
        }
    } catch (_: java.security.GeneralSecurityException) {
        null
    } catch (_: IOException) {
        null
    }

    companion object {
        private const val TIMEOUT_MS = 4_000
        private const val EXCHANGE_MS = 2_000
        private const val IPV4_TARGET = "8.8.8.8"
        private const val IPV6_TARGET = "2001:4860:4860::8888"

        /** Answers with the address of the resolver that asked, and the client subnet if it was passed on. */
        const val RESOLVER_NAME = "o-o.myaddr.l.google.com"
        private val STUN_SERVERS = listOf("stun.cloudflare.com" to 3478, "stun.l.google.com" to 19302)
    }
}

/** The few parts of a DNS message the leak test needs. */
internal object DnsMessage {
    private fun header(questions: Int) = ByteArray(12).also {
        val id = SecureRandom().nextInt()
        it[0] = (id shr 8).toByte()
        it[1] = id.toByte()
        it[2] = 1 // recursion desired
        it[5] = questions.toByte()
    }

    fun empty(): ByteArray = header(0)

    fun text(name: String): ByteArray = ByteArrayOutputStream().apply {
        write(header(1))
        for (label in name.split('.')) {
            write(label.length)
            write(label.toByteArray(Charsets.US_ASCII))
        }
        write(byteArrayOf(0, 0, 16, 0, 1))
    }.toByteArray()

    fun answers(question: ByteArray, reply: ByteArray): Boolean =
        reply.size >= 12 && reply[0] == question[0] && reply[1] == question[1] && reply[2] < 0

    /** The TXT records of a reply. Anything malformed ends the list. */
    fun texts(reply: ByteArray): List<String> = buildList {
        try {
            var at = 12
            repeat(u16(reply, 4)) { at = afterName(reply, at) + 4 }
            repeat(minOf(u16(reply, 6), 16)) {
                at = afterName(reply, at)
                val type = u16(reply, at)
                val end = at + 10 + u16(reply, at + 8)
                at += 10
                if (type == 16) {
                    val text = StringBuilder()
                    while (at < end) {
                        val size = reply[at].toInt() and 0xff
                        require(at + 1 + size <= end)
                        text.append(String(reply, at + 1, size, Charsets.US_ASCII))
                        at += 1 + size
                    }
                    // Shown to the user and compared with addresses, so nothing else may get through.
                    if (text.length in 2..128 && text.all { it in '0'..'9' || it in 'a'..'z' || it in ".:/- " }) add(text.toString())
                }
                at = end
            }
        } catch (_: IndexOutOfBoundsException) {
        } catch (_: IllegalArgumentException) {
        }
    }

    private fun u16(data: ByteArray, at: Int) = ((data[at].toInt() and 0xff) shl 8) or (data[at + 1].toInt() and 0xff)

    private fun afterName(data: ByteArray, start: Int): Int {
        var at = start
        while (true) {
            val size = data[at].toInt() and 0xff
            if (size >= 0xc0) return at + 2
            if (size == 0) return at + 1
            at += size + 1
        }
    }
}

/** RFC 5389 binding requests. */
internal object StunMessage {
    private const val COOKIE = 0x2112A442

    fun question(): ByteArray = ByteArray(20).also {
        val transaction = ByteArray(12).also(SecureRandom()::nextBytes)
        it[1] = 1
        for (i in 0..3) it[4 + i] = (COOKIE ushr (24 - 8 * i)).toByte()
        transaction.copyInto(it, 8)
    }

    fun answers(question: ByteArray, reply: ByteArray): Boolean =
        reply.size >= 20 && reply[0].toInt() == 1 && reply[1].toInt() == 1 &&
            (4 until 20).all { reply[it] == question[it] }

    fun address(reply: ByteArray): String? {
        var at = 20
        var plain: ByteArray? = null
        while (at + 4 <= reply.size) {
            val type = ((reply[at].toInt() and 0xff) shl 8) or (reply[at + 1].toInt() and 0xff)
            val size = ((reply[at + 2].toInt() and 0xff) shl 8) or (reply[at + 3].toInt() and 0xff)
            val body = at + 4
            if (body + size > reply.size) break
            if ((type == 0x0020 || type == 0x0001) && (size == 8 || size == 20)) {
                val raw = reply.copyOfRange(body + 4, body + size)
                if (type == 0x0001) plain = raw
                else {
                    for (i in raw.indices) raw[i] = (raw[i].toInt() xor reply[4 + i].toInt()).toByte()
                    return InetAddress.getByAddress(raw).hostAddress
                }
            }
            at = body + (size + 3) / 4 * 4
        }
        return plain?.let { InetAddress.getByAddress(it).hostAddress }
    }
}
