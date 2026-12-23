package io.weave.client.core.engine

import android.net.VpnService
import android.os.Build
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.weave.client.core.diagnostics.CoreApi
import io.weave.client.core.diagnostics.DiagnosisStep
import io.weave.client.core.diagnostics.DiagnosisTarget
import io.weave.client.core.diagnostics.FailureReason
import io.weave.client.core.diagnostics.MeasureFailure
import io.weave.client.core.diagnostics.MeasureLine
import io.weave.client.core.ipc.CoreClient
import io.weave.client.core.vpn.VpnRuntimeState
import io.weave.client.core.vpn.WeaveVpnService
import io.weave.client.data.RuntimeSettingsStore
import io.weave.client.domain.ConnectionState
import io.weave.client.domain.RouteKind
import io.weave.client.domain.RouteTarget
import io.weave.client.domain.RoutingMode
import io.weave.client.ui.CoreMeasureSource
import io.weave.client.subscription.SubscriptionPayloadParser
import io.weave.client.subscription.SubscriptionSecretStore
import io.weave.client.watchdogMillis
import java.io.InputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.ByteBuffer
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Opt-in like MihomoVpnServiceIntegrationTest: an isolated emulator, a local proxy, no real destination. */
@RunWith(AndroidJUnit4::class)
class MeasureVpnTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val api = CoreApi(context)
    private val uploaded = AtomicLong()

    @Test fun everyMeasurementRunsThroughTheRealCore() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        assumeTrue(InstrumentationRegistry.getArguments().getString("isolatedVpnTest") == "true")
        assumeTrue(Build.FINGERPRINT.contains("generic") || Build.MODEL.contains("sdk_gphone"))
        assumeTrue("Grant VPN permission in the isolated emulator first", VpnService.prepare(context) == null)
        instrumentation.runOnMainSync { CoreClient.attach(context) }
        assertTrue(CoreClient.awaitConnected(watchdogMillis(local = 5_000, hosted = 60_000)))
        assumeTrue(VpnRuntimeState.snapshot.value.state == ConnectionState.DISCONNECTED)
        val settings = RuntimeSettingsStore(context)
        val previousMode = settings.routingMode()
        val previousTarget = settings.defaultRouteTarget()
        val store = SubscriptionSecretStore(context)
        val pool = Executors.newCachedThreadPool()
        val upstream = ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"))
        val stun = DatagramSocket(0, InetAddress.getByName("127.0.0.1"))
        pool.submit { serve(upstream, pool::submit) }
        pool.submit { answerStun(stun) }
        var fixtureId: String? = null
        try {
            val payload = "proxies: [" + listOf("Measure fixture", "Spare fixture").joinToString {
                "{name: '$it', type: http, server: 127.0.0.1, port: ${upstream.localPort}}"
            } + "]"
            val saved = store.save("Measure fixture", "inline://fixture", payload, SubscriptionPayloadParser().parse(payload))
            fixtureId = saved.id
            settings.setRoutingMode(RoutingMode.GLOBAL)
            settings.setDefaultRouteTarget(RouteTarget(RouteKind.FIXED, "fixture", saved.id, saved.nodes.first().id))
            connect()

            val node = MeasureLine(MeasureLine.Kind.NODE, saved.id, saved.nodes.first().name)
            val web = DiagnosisTarget("198.51.100.23", 443)
            val refused = api.measureLatency(node, web, 2)
            assertEquals(2, refused.samples.size)
            assertEquals("the fixture does not speak TLS", 0, refused.succeeded)
            assertTrue(refused.reason != null && refused.chain.isNotEmpty())

            val down = api.measureSpeed(node, "http://198.51.100.23/file", false, 4_000_000)
            assertTrue("$down", down.mbps > 0 && down.bytes in 1..8_000_000)
            assertTrue(down.chain.first().endsWith("Measure fixture"))
            val up = api.measureSpeed(MeasureLine.RULES, "http://198.51.100.23/up", true, 4_000_000)
            assertTrue("$up", up.mbps > 0 && uploaded.get() > 0)
            assertEquals(FailureReason.STATUS, reason { api.measureSpeed(node, "http://198.51.100.23/missing", false, 1_000_000) })
            assertEquals(FailureReason.LINE, reason { api.measureLatency(node.copy(node = "Gone"), web, 1) })

            // Only the default exit is loaded until a measurement asks for another node.
            val spare = node.copy(node = saved.nodes.last().name)
            assertTrue(api.nodeLoaded(node))
            assertFalse(api.nodeLoaded(spare))
            val source = CoreMeasureSource(context)
            val session = source.session.of(VpnRuntimeState.snapshot.value)
            source.load(listOf(MeasureLine.DIRECT, node, spare))
            assertEquals("the open tool survives", session, source.session.of(VpnRuntimeState.snapshot.value))
            val spareDown = api.measureSpeed(spare, "http://198.51.100.23/file", false, 1_000_000)
            assertTrue(spareDown.chain.first().endsWith("Spare fixture"))
            val revision = VpnRuntimeState.snapshot.value.revision
            source.load(listOf(node, spare))
            assertEquals("loaded nodes need no reconnect", revision, VpnRuntimeState.snapshot.value.revision)

            // A log without rows for longer than the connect timeout is quiet, not broken.
            assertEquals(null, withTimeoutOrNull(5_000) { api.streamLogs("error") {}; "ended" })

            val server = "127.0.0.1:${stun.localPort}"
            assertFalse("HTTP proxies carry no UDP", api.measureUdp(node, listOf(server), server).supported)
            val udp = api.measureUdp(MeasureLine.DIRECT, listOf(server), server)
            assertEquals("$udp", DiagnosisStep.State.OK, udp.udp.state)
            assertEquals(DiagnosisStep.State.FAILED, udp.quic.state)
            assertTrue(udp.address, udp.address.startsWith("127.0.0.1"))

            assertTrue(reason { api.inspectTls(node, web) } != null)

            // The app's own process may use ping sockets; no privilege is involved.
            val trace = api.traceRoute(null, "127.0.0.1")
            assertTrue("$trace", trace.reached && trace.hops.single().address == "127.0.0.1")
            val mtu = api.pathMtu(null, "127.0.0.1")
            assertTrue("$mtu", (mtu.pathMtu ?: 0) >= 1280)
            assertTrue(api.traceRoute(node, "").reached)
        } finally {
            if (VpnRuntimeState.snapshot.value.state != ConnectionState.DISCONNECTED) disconnect()
            settings.setRoutingMode(previousMode)
            previousTarget?.let(settings::setDefaultRouteTarget) ?: settings.clearDefaultRouteTarget()
            fixtureId?.let(store::delete)
            upstream.close()
            stun.close()
            pool.shutdownNow()
            instrumentation.runOnMainSync { CoreClient.detach() }
        }
    }

    private suspend fun reason(block: suspend () -> Any): FailureReason? = try {
        block()
        null
    } catch (error: MeasureFailure) {
        error.reason
    }

    private suspend fun connect() {
        WeaveVpnService.start(context)
        val started = withTimeout(watchdogMillis(local = 30_000, hosted = 180_000)) {
            VpnRuntimeState.snapshot.first { it.state == ConnectionState.CONNECTED || it.state == ConnectionState.ERROR }
        }
        assertEquals(started.message, ConnectionState.CONNECTED, started.state)
    }

    private suspend fun disconnect() {
        WeaveVpnService.stop(context)
        withTimeout(watchdogMillis(local = 15_000, hosted = 90_000)) { VpnRuntimeState.snapshot.first { it.state == ConnectionState.DISCONNECTED } }
        InstrumentationRegistry.getInstrumentation().waitForIdleSync()
        delay(250)
    }

    /** An HTTP proxy that answers for the test address itself, so nothing leaves the device. */
    private fun serve(upstream: ServerSocket, launch: (Runnable) -> Unit) {
        while (!upstream.isClosed) {
            val client = runCatching { upstream.accept() }.getOrNull() ?: break
            launch(Runnable { runCatching { client.use(::answer) } })
        }
    }

    private fun answer(client: Socket) {
        client.soTimeout = 5_000
        val input = client.getInputStream().buffered()
        val output = client.getOutputStream()
        val connect = headers(input)
        if (!connect.startsWith("CONNECT 198.51.100.23:80 ")) {
            output.write("HTTP/1.1 200 OK\r\n\r\nnot tls".toByteArray())
            return
        }
        output.write("HTTP/1.1 200 Connection Established\r\n\r\n".toByteArray())
        while (true) {
            val request = headers(input).ifEmpty { return }
            val length = Regex("(?i)content-length: (\\d+)").find(request)?.groupValues?.get(1)?.toInt() ?: 0
            var left = length
            val block = ByteArray(65_536)
            while (left > 0) {
                val count = input.read(block, 0, minOf(left, block.size))
                if (count < 0) return
                left -= count
                uploaded.addAndGet(count.toLong())
            }
            when {
                request.startsWith("GET /file") -> {
                    output.write("HTTP/1.1 200 OK\r\nContent-Length: 1048576\r\n\r\n".toByteArray())
                    repeat(16) { output.write(block) }
                }
                request.startsWith("POST /up") -> output.write("HTTP/1.1 200 OK\r\nContent-Length: 0\r\n\r\n".toByteArray())
                else -> output.write("HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\n\r\n".toByteArray())
            }
            output.flush()
        }
    }

    private fun headers(input: InputStream): String {
        val text = StringBuilder()
        while (!text.endsWith("\r\n\r\n")) {
            val next = input.read()
            if (next < 0) return ""
            text.append(next.toChar())
        }
        return text.toString()
    }

    /** Answers STUN binding requests with the sender's address and ignores everything else. */
    private fun answerStun(socket: DatagramSocket) {
        val packet = DatagramPacket(ByteArray(2_048), 2_048)
        while (!socket.isClosed) {
            packet.length = 2_048
            if (runCatching { socket.receive(packet) }.isFailure) break
            val request = ByteBuffer.wrap(packet.data, 0, packet.length)
            if (packet.length < 20 || request.getShort(0) != 1.toShort() || request.getInt(4) != 0x2112A442) continue
            val reply = ByteBuffer.allocate(32).putShort(0x0101).putShort(12).put(packet.data, 4, 16)
                .putShort(0x0020).putShort(8).putShort(1).putShort((packet.port xor 0x2112).toShort())
                .putInt(ByteBuffer.wrap(packet.address.address).int xor 0x2112A442)
            socket.send(DatagramPacket(reply.array(), 32, packet.socketAddress))
        }
    }
}
