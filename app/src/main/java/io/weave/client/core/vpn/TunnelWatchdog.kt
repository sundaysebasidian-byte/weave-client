package io.weave.client.core.vpn

import io.weave.client.core.engine.MihomoTunDefaults
import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.SocketTimeoutException
import kotlinx.coroutines.delay

/**
 * Notices a tunnel that Android still routes to but nobody reads any more. Neither the system nor the
 * core reports that, so apps would simply lose the Internet. The question goes through the tunnel to
 * the core and is answered there: no name leaves the phone, and it also works while offline.
 */
internal class TunnelWatchdog(
    private val current: () -> Boolean,
    private val answers: (attempt: Int) -> Answer,
    private val pause: suspend (Long) -> Unit = { delay(it) },
) {
    // Only trust silence from a tunnel that has answered before. If this phone never lets the question
    // through, for example because Weave itself is excluded, there is nothing to learn from it.
    private var proven = false
    private var refusals = 0

    enum class Answer { YES, NO, NO_ROUTE }
    enum class Verdict { FINE, STALLED, BLOCKED }

    /** For a new tunnel. */
    fun reset() {
        proven = false
        refusals = 0
    }

    /**
     * STALLED when a tunnel that used to answer has stopped. BLOCKED when a new tunnel never lets an
     * answer back to Weave itself, although the question went into it.
     */
    suspend fun check(): Verdict {
        var routed = true
        repeat(ATTEMPTS) { attempt ->
            if (!current()) return Verdict.FINE
            when (answers(attempt)) {
                Answer.YES -> {
                    proven = true
                    refusals = 0
                    return Verdict.FINE
                }
                Answer.NO -> Unit
                Answer.NO_ROUTE -> routed = false
            }
            if (!proven && !routed) return Verdict.FINE
            pause(BETWEEN_MS)
        }
        if (!current()) return Verdict.FINE
        // A new tunnel has to prove itself first, so this can never replace tunnels in a loop.
        if (proven) return Verdict.STALLED.also { proven = false }
        return if (++refusals == REFUSALS) Verdict.BLOCKED else Verdict.FINE
    }

    companion object {
        const val FIRST_MS = 1_500L
        const val INTERVAL_MS = 20_000L
        const val ATTEMPTS = 4
        const val BETWEEN_MS = 500L
        const val REFUSALS = 2
        private const val TIMEOUT_MS = 1_500

        // A DNS header without a question. The core refuses it at once instead of asking a server.
        private fun question(id: Int) = ByteArray(12).also {
            it[0] = (id shr 8).toByte()
            it[1] = id.toByte()
            it[2] = 1
        }

        fun ask(tunnel: MihomoTunDefaults.TunAddress): Answer = try {
            DatagramSocket().use { socket ->
                socket.soTimeout = TIMEOUT_MS
                socket.connect(InetAddress.getByName(tunnel.dns), 53)
                // Without its route the question would leave through the Wi-Fi, where a router that
                // answers every DNS packet could pass for the core.
                if (socket.localAddress != InetAddress.getByName(tunnel.gateway)) return Answer.NO_ROUTE
                val id = (System.nanoTime() ushr 8).toInt() and 0xffff
                val out = question(id)
                socket.send(DatagramPacket(out, out.size))
                val reply = DatagramPacket(ByteArray(512), 512)
                socket.receive(reply)
                if (reply.length >= 12 && reply.data[0] == out[0] && reply.data[1] == out[1]) Answer.YES else Answer.NO
            }
        } catch (_: SocketTimeoutException) {
            Answer.NO
        } catch (_: IOException) {
            Answer.NO_ROUTE
        }
    }
}
