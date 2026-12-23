package io.weave.client.core.engine

import android.net.Uri
import android.net.VpnService
import android.os.Build
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.weave.client.core.control.AppControl
import io.weave.client.core.control.LiveControl
import io.weave.client.core.diagnostics.CoreApi
import io.weave.client.core.diagnostics.FailureReason
import io.weave.client.core.diagnostics.PacketCapture
import io.weave.client.core.ipc.CoreClient
import io.weave.client.core.vpn.VpnRuntimeState
import io.weave.client.core.vpn.WeaveVpnService
import io.weave.client.data.AppControlStore
import io.weave.client.data.RuntimeSettingsStore
import io.weave.client.domain.ConnectionState
import io.weave.client.domain.RouteKind
import io.weave.client.domain.RouteTarget
import io.weave.client.domain.RoutingMode
import io.weave.client.subscription.SubscriptionPayloadParser
import io.weave.client.subscription.SubscriptionSecretStore
import io.weave.client.watchdogMillis
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.Executors
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Opt-in like NetworkRecordsVpnTest. The test APK is the limited app; the app under test is the other one. */
@RunWith(AndroidJUnit4::class)
class AppControlVpnTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val limited = instrumentation.context.packageName
    private val api = CoreApi(context)
    private val controls = AppControlStore(context)

    @Test fun limitsFollowTheScreenAndTheCounterWithoutAReconnectAndCaptureHoldsOneApp() = runBlocking {
        assumeTrue(InstrumentationRegistry.getArguments().getString("isolatedVpnTest") == "true")
        assumeTrue(Build.FINGERPRINT.contains("generic") || Build.MODEL.contains("sdk_gphone"))
        assumeTrue("Connection owners need Android 10", Build.VERSION.SDK_INT >= 29)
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
        pool.submit { serve(upstream, pool::submit) }
        var fixtureId: String? = null
        try {
            wake()
            shell("cmd netpolicy set metered-network $WIFI undefined")
            shell("svc wifi enable")
            withTimeout(watchdogMillis(local = 20_000, hosted = 120_000)) { while (!onFreeWifi()) delay(250) }
            controls.reset()
            controls.saveUsage(emptyMap())
            val payload = "proxies: [{name: 'Control fixture', type: http, server: 127.0.0.1, port: ${upstream.localPort}}]"
            val saved = store.save("Control fixture", "inline://fixture", payload, SubscriptionPayloadParser().parse(payload))
            fixtureId = saved.id
            settings.setRoutingMode(RoutingMode.GLOBAL)
            settings.setDefaultRouteTarget(RouteTarget(RouteKind.FIXED, "fixture", saved.id, saved.nodes.single().id))
            controls.put(AppControl(limited, offScreen = true))
            connect()
            val revision = VpnRuntimeState.snapshot.value.revision
            assertTrue("the unlocked phone must not block", fetch(OTHER_BYTES) > 0)

            // The screen goes off: the limited app stops, the other app's open connection stays.
            assertTrue(api.startRecording())
            Socket().use { open ->
                open.soTimeout = 60_000
                open.connect(InetSocketAddress(OWN, 443), 60_000)
                shell("input keyevent KEYCODE_SLEEP")
                await("blocked with the screen off") { it.blocked }
                assertEquals(0, fetch(OTHER_BYTES))
                assertTrue(live().refused > 0)
                open.getOutputStream().apply { write("GET 100\n".toByteArray()); flush() }
                assertEquals(100, open.getInputStream().readBytes().size)
            }
            assertTrue(api.networkRecord().requests.any { it.reason == FailureReason.CONTROL })
            wake()
            await("allowed after unlocking") { !it.blocked }
            assertTrue(fetch(OTHER_BYTES) > 0)

            // Android's own log decides what is on screen; losing access to it must not let the app through.
            usageAccess(true)
            shell("input keyevent KEYCODE_HOME")
            controls.put(AppControl(limited, background = true))
            applyControls()
            await("blocked in the background") { it.blocked }
            assertEquals(0, fetch(OTHER_BYTES))
            assertEquals(100, own(100))
            shell("am start -W -n $limited/io.weave.client.fixtures.ScreenFixtureActivity")
            await("allowed on screen") { !it.blocked }
            assertTrue(fetch(OTHER_BYTES) > 0)
            shell("input keyevent KEYCODE_HOME")
            await("blocked after leaving") { it.blocked }
            shell("am start -W -n $limited/io.weave.client.fixtures.ScreenFixtureActivity")
            await("allowed again on screen") { !it.blocked }
            usageAccess(false)
            await("blocked without access, although on screen") { it.blocked }
            assertEquals(0, fetch(OTHER_BYTES))
            assertTrue(notified("access"))
            usageAccess(true)
            await("allowed after access came back") { !it.blocked }
            assertFalse(notified("access"))
            shell("input keyevent KEYCODE_HOME")

            // The counter starts when the limit is set, and reaching it closes the app's way out.
            controls.put(AppControl(limited, limitBytes = 200_000))
            applyControls()
            assertTrue(live().used < OTHER_BYTES)
            assertTrue(fetch(50_000) >= 50_000)
            await("traffic is counted") { it.used in 50_000..80_000 && !it.blocked }
            fetch(400_000)
            await("blocked at the limit") { it.blocked && it.used >= 200_000 }
            assertEquals(0, fetch(OTHER_BYTES))
            assertEquals(100, own(100))
            assertEquals("limits must not reconnect the tunnel", revision, VpnRuntimeState.snapshot.value.revision)

            // The usage outlives the session.
            disconnect()
            assertTrue(controls.usage().getValue(limited).used >= 200_000)
            connect()
            await("still blocked after reconnecting") { it.blocked }
            assertEquals(0, fetch(OTHER_BYTES))
            controls.remove(limited)
            applyControls()
            assertTrue(fetch(OTHER_BYTES) > 0)

            capture()

            // Last, because the emulator reconnects its Wi-Fi to change this flag, a real handover.
            controls.put(AppControl(limited, metered = true))
            applyControls()
            await("allowed on free Wi-Fi") { !it.blocked }
            assertTrue(fetch(OTHER_BYTES) > 0)
            shell("cmd netpolicy set metered-network $WIFI true")
            await("blocked on metered Wi-Fi") { it.blocked }
            assertEquals(0, fetch(OTHER_BYTES))
            shell("cmd netpolicy set metered-network $WIFI undefined")
            await("allowed again") { !it.blocked }
        } finally {
            wake()
            usageAccess(null)
            shell("cmd netpolicy set metered-network $WIFI undefined")
            runCatching { api.stopCapture() }
            PacketCapture.file(context).delete()
            if (VpnRuntimeState.snapshot.value.state != ConnectionState.DISCONNECTED) disconnect()
            controls.reset()
            controls.saveUsage(emptyMap())
            settings.setRoutingMode(previousMode)
            previousTarget?.let(settings::setDefaultRouteTarget) ?: settings.clearDefaultRouteTarget()
            fixtureId?.let(store::delete)
            upstream.close()
            pool.shutdownNow()
            instrumentation.runOnMainSync { CoreClient.detach() }
        }
    }

    private suspend fun capture() {
        assertFalse(api.captureStatus().running)
        @Suppress("DEPRECATION")
        val uid = context.packageManager.getPackageUid(limited, 0)
        assertTrue(api.startCapture(uid, 2L shl 20, 60).running)
        assertTrue(runCatching { api.startCapture(uid, 2L shl 20, 60) }.isFailure)
        assertTrue(fetch(20_000) >= 20_000)
        assertEquals(100, own(100))
        // Packets are written as they pass; wait for the closing handshake to be there too.
        delay(500)
        val status = api.stopCapture()
        assertFalse(status.running)
        assertEquals(PacketCapture.End.USER, status.end)
        assertTrue(status.packets > 5)
        val data = ByteBuffer.wrap(PacketCapture.file(context).readBytes()).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(status.bytes, data.capacity().toLong())
        assertEquals(0xa1b2c3d4.toInt(), data.getInt(0))
        assertEquals(101, data.getInt(20))
        data.position(24)
        var packets = 0L
        var payload = 0
        while (data.hasRemaining()) {
            data.position(data.position() + 8)
            val size = data.getInt()
            data.getInt()
            val start = data.position()
            assertEquals("IPv4 only in this fixture", 4, data.get(start).toInt() shr 4)
            fun address(at: Int) = (0..3).joinToString(".") { (data.get(start + at + it).toInt() and 0xff).toString() }
            assertTrue("${address(12)} -> ${address(16)}", address(12) == THEIRS || address(16) == THEIRS)
            if (address(12) == THEIRS) payload += size - 40
            data.position(start + size)
            packets++
        }
        assertEquals(status.packets, packets)
        assertTrue("both directions belong in the file: $payload", payload >= 19_000)
        // A new session must not continue the old file.
        assertTrue(api.startCapture(uid, 2L shl 20, 60).running)
        disconnect()
        connect()
        assertFalse(api.captureStatus().running)
    }

    private suspend fun live(): LiveControl = checkNotNull(CoreClient.controls()).apps.getValue(limited)

    /** A slow guest can miss the reply deadline although the limits were applied. */
    private suspend fun applyControls() {
        val end = System.nanoTime() + watchdogMillis(local = 10_000, hosted = 120_000) * 1_000_000
        while (CoreClient.controls(changed = true) == null) {
            assertTrue("the service never applied the limits", System.nanoTime() < end)
        }
    }

    private suspend fun await(what: String, ready: (LiveControl) -> Boolean) {
        var last: LiveControl? = null
        val end = System.nanoTime() + watchdogMillis(local = 15_000, hosted = 180_000) * 1_000_000
        while (System.nanoTime() < end) {
            last = CoreClient.controls()?.apps?.get(limited) ?: last
            if (last?.let(ready) == true) return
            delay(250)
        }
        throw AssertionError("$what: $last")
    }

    private fun fetch(bytes: Int): Int = checkNotNull(context.contentResolver.call(
        Uri.parse("content://$limited.traffic-fixture"), "GET $bytes", THEIRS, null,
    )).getInt("received")

    private fun own(bytes: Int): Int = runCatching {
        Socket().use { client ->
            client.soTimeout = 60_000
            client.connect(InetSocketAddress(OWN, 443), 60_000)
            client.getOutputStream().apply { write("GET $bytes\n".toByteArray()); flush() }
            client.getInputStream().readBytes().size
        }
    }.getOrDefault(0)

    private fun shell(command: String) {
        android.os.ParcelFileDescriptor.AutoCloseInputStream(instrumentation.uiAutomation.executeShellCommand(command)).use { it.readBytes() }
    }

    private fun usageAccess(on: Boolean?) =
        shell("appops set ${context.packageName} GET_USAGE_STATS ${when (on) { true -> "allow"; false -> "ignore"; null -> "default" }}")

    private fun notified(tag: String) = context.getSystemService(android.app.NotificationManager::class.java)
        .activeNotifications.any { it.tag == tag }

    private fun onFreeWifi(): Boolean {
        val manager = context.getSystemService(android.net.ConnectivityManager::class.java)
        val now = manager.getNetworkCapabilities(manager.activeNetwork) ?: return false
        return now.hasTransport(android.net.NetworkCapabilities.TRANSPORT_WIFI) &&
            now.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
    }

    private fun wake() {
        shell("input keyevent KEYCODE_WAKEUP")
        shell("wm dismiss-keyguard")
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
        instrumentation.waitForIdleSync()
        delay(500)
    }

    private fun serve(upstream: ServerSocket, launch: (Runnable) -> Unit) {
        while (!upstream.isClosed) {
            val client = runCatching { upstream.accept() }.getOrNull() ?: break
            launch(Runnable {
                runCatching {
                    client.use {
                        it.soTimeout = 60_000
                        val reader = it.getInputStream().bufferedReader()
                        val request = reader.readLine().orEmpty()
                        while (!reader.readLine().isNullOrEmpty()) { }
                        val output = it.getOutputStream()
                        if (request.startsWith("CONNECT 198.51.100.")) {
                            output.write("HTTP/1.1 200 Connection Established\r\n\r\n".toByteArray())
                            output.flush()
                            reader.readLine()?.removePrefix("GET ")?.toIntOrNull()?.let { size -> output.write(ByteArray(size)) }
                        } else output.write("HTTP/1.1 204 No Content\r\nConnection: close\r\n\r\n".toByteArray())
                        output.flush()
                    }
                }
            })
        }
    }

    private companion object {
        const val THEIRS = "198.51.100.23"
        const val OWN = "198.51.100.24"
        const val WIFI = "AndroidWifi"
        const val OTHER_BYTES = 1_000
    }
}
