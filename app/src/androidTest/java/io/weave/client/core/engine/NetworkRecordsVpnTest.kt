package io.weave.client.core.engine

import android.app.PendingIntent
import android.content.Intent
import android.content.pm.PackageInstaller
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.VpnService
import android.os.Build
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.weave.client.core.diagnostics.ConnectionDiagnosis
import io.weave.client.core.diagnostics.CoreApi
import io.weave.client.core.diagnostics.DiagnosisStep
import io.weave.client.core.diagnostics.DiagnosisTarget
import io.weave.client.core.diagnostics.NetworkRecord
import io.weave.client.core.diagnostics.RecordedRequest
import io.weave.client.core.ipc.CoreClient
import io.weave.client.core.vpn.ConnectionGuard
import io.weave.client.core.vpn.UpdateInstallPermit
import io.weave.client.core.vpn.UpdatePausePhase
import io.weave.client.core.vpn.VpnRuntimeState
import io.weave.client.core.vpn.WeaveVpnService
import io.weave.client.data.RuntimeSettingsStore
import io.weave.client.domain.ConnectionState
import io.weave.client.domain.RouteKind
import io.weave.client.domain.RouteTarget
import io.weave.client.domain.RoutingMode
import io.weave.client.MainActivity
import io.weave.client.onEmulator
import io.weave.client.subscription.SubscriptionPayloadParser
import io.weave.client.subscription.SubscriptionSecretStore
import io.weave.client.watchdogMillis
import io.weave.client.ui.update.NextInstallReceiver
import io.weave.client.ui.update.NextInstallResults
import java.io.File
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.Executors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

// Exact scoped output from Android's AppOps shell; never interpret an error as permission.
internal fun installRequestAppOpMode(output: String): String? {
    if (output.length > 4_096) return null
    val clean = output.trim()
    val modes = "allow|ignore|deny|default|foreground"
    if (clean == "No operations.") return "default" // Older shells without the default-mode line.
    val implicit = Regex("""^No operations\.[\r]?\nDefault mode: ($modes)$""")
    val packageEntry = Regex("""^REQUEST_INSTALL_PACKAGES: ($modes)(?:;[^\r\n]*)?$""")
    return (implicit.matchEntire(clean) ?: packageEntry.matchEntire(clean))?.groupValues?.get(1)
}
private class InstallerPermissionFixtureFailure(cause: Throwable) : IllegalStateException(null, cause)
private class InstallerPackageSessionFailure(cause: Throwable) : IllegalStateException(null, cause)
private class InstallerSystemTargetFailure(cause: Throwable) : IllegalStateException(null, cause)
private class InstallerPermissionRestoreFailure(cause: Throwable) : IllegalStateException(null, cause)

/** Opt-in like MihomoVpnServiceIntegrationTest: an isolated emulator, a local proxy, no real destination. */
@RunWith(AndroidJUnit4::class)
class NetworkRecordsVpnTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val api = CoreApi(context)

    @Test fun realTunTrafficIsRecordedDiagnosedAndForgotten() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        assumeTrue(InstrumentationRegistry.getArguments().getString("isolatedVpnTest") == "true")
        assumeTrue(onEmulator())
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
            val payload = "proxies: [{name: 'Record fixture', type: http, server: 127.0.0.1, port: ${upstream.localPort}}]"
            val saved = store.save("Record fixture", "inline://fixture", payload, SubscriptionPayloadParser().parse(payload))
            fixtureId = saved.id
            settings.setRoutingMode(RoutingMode.GLOBAL)
            settings.setDefaultRouteTarget(RouteTarget(RouteKind.FIXED, "fixture", saved.id, saved.nodes.single().id))
            connect()

            assertFalse(api.networkRecord().enabled)
            talk("198.51.100.23")
            assertTrue("nothing may be kept before the user starts", api.networkRecord().requests.isEmpty())

            assertTrue(api.startRecording())
            assertEquals("weave-tun-response", talk("198.51.100.23"))
            talk("198.51.100.99")
            runCatching { InetAddress.getAllByName("records-fixture.example") }
            val record = await { record ->
                record.requests.any { it.host == "198.51.100.23" } && record.requests.any { it.host == "198.51.100.99" } &&
                    record.queries.any { it.name == "records-fixture.example" }
            }
            val closed = record.requests.first { it.host == "198.51.100.23" }
            assertEquals(RecordedRequest.Outcome.CLOSED, closed.outcome)
            assertEquals(443, closed.port)
            assertTrue(closed.upload > 0 && closed.download > 0)
            assertTrue(closed.rule.isNotBlank() && closed.chain.isNotEmpty())
            if (Build.VERSION.SDK_INT >= 29) assertEquals(android.os.Process.myUid(), closed.uid)
            val failed = record.requests.first { it.host == "198.51.100.99" }
            assertEquals(RecordedRequest.Outcome.FAILED, failed.outcome)
            assertTrue(failed.reason != null)

            val usage = api.ruleUsage()
            assertTrue(usage.total > 0 && usage.usedTotal > 0 && usage.used.all { it.hits > 0 })

            val plain = api.diagnose(DiagnosisTarget("198.51.100.23", 8080), 0, "")
            assertEquals(ConnectionDiagnosis.Exit.PROXY, plain.exit)
            assertEquals(ConnectionDiagnosis.Verdict.UNVERIFIED, plain.verdict)
            // The fixture accepts the tunnel but does not speak TLS, which only a real handshake can notice.
            val tls = api.diagnose(DiagnosisTarget("198.51.100.23", 443), 0, "")
            assertEquals(DiagnosisStep.State.FAILED, tls.target.state)

            disconnect()
            connect()
            val next = api.networkRecord()
            assertFalse("recording must not survive a disconnect", next.enabled)
            assertTrue(next.requests.isEmpty() && next.queries.isEmpty())
        } finally {
            if (VpnRuntimeState.snapshot.value.state != ConnectionState.DISCONNECTED) disconnect()
            settings.setRoutingMode(previousMode)
            previousTarget?.let(settings::setDefaultRouteTarget) ?: settings.clearDefaultRouteTarget()
            fixtureId?.let(store::delete)
            upstream.close()
            pool.shutdownNow()
            instrumentation.runOnMainSync { CoreClient.detach() }
        }
    }

    @Test fun updateCancellationResumesOnlyTheRetiredAppTunnel() = runBlocking<Unit> {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        // The test must execute in the existing disposable ARM64 VPN phase.
        assertTrue(InstrumentationRegistry.getArguments().getString("isolatedVpnTest") == "true")
        assertTrue(onEmulator())
        assertTrue("Grant VPN permission on the disposable guest", VpnService.prepare(context) == null)
        val settings = RuntimeSettingsStore(context)
        val mode = settings.routingMode()
        val target = settings.defaultRouteTarget()
        val store = SubscriptionSecretStore(context)
        val pool = Executors.newCachedThreadPool()
        val upstream = ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"))
        pool.submit { serve(upstream, pool::submit) }
        val cm = checkNotNull(context.getSystemService(ConnectivityManager::class.java))
        fun route() = cm.activeNetwork?.takeIf {
            cm.getNetworkCapabilities(it)?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true
        }
        var fixture: String? = null
        var realSession: Int? = null
        var cancelUi: ActivityScenario<MainActivity>? = null
        var restoreInstallAppOp: String? = null
        val installer = context.packageManager.packageInstaller
        fun shell(command: String): String =
            android.os.ParcelFileDescriptor.AutoCloseInputStream(instrumentation.uiAutomation.executeShellCommand(command))
                .bufferedReader().use { it.readText().trim() }
        instrumentation.runOnMainSync { CoreClient.attach(context) }
        try {
            assertTrue(CoreClient.awaitConnected(watchdogMillis(local = 5_000, hosted = 60_000)))
            assertTrue("start disconnected", route() == null)
            val payload = "proxies: [{name: 'Update fixture', type: http, server: 127.0.0.1, port: " +
                upstream.localPort + "}]"
            val saved = store.save("Update fixture", "inline://fixture", payload, SubscriptionPayloadParser().parse(payload))
            fixture = saved.id
            settings.setRoutingMode(RoutingMode.GLOBAL)
            settings.setDefaultRouteTarget(RouteTarget(RouteKind.FIXED, "fixture", saved.id, saved.nodes.single().id))
            connect()
            val old = checkNotNull(route())
            assertEquals("weave-tun-response", talk("198.51.100.23"))

            // Only this disposable guest and only the app under test. Do not change Android's
            // package verifier, network or general security settings.
            check(Build.VERSION.SDK_INT >= 31)
            val pkg = context.packageName
            check(pkg == "io.weave.client.next")
            try {
                if (!context.packageManager.canRequestPackageInstalls()) {
                    val appOp = shell("cmd appops get " + pkg + " REQUEST_INSTALL_PACKAGES")
                    val previous = checkNotNull(installRequestAppOpMode(appOp))
                    // A pre-existing allow with an effective denial indicates a different policy.
                    // Never try to override a UID/owner/system policy, even on this guest.
                    check(previous != "allow")
                    restoreInstallAppOp = previous
                    check(shell("cmd appops set " + pkg + " REQUEST_INSTALL_PACKAGES allow").isEmpty())
                    check(installRequestAppOpMode(shell("cmd appops get " + pkg + " REQUEST_INSTALL_PACKAGES")) == "allow")
                    check(context.packageManager.canRequestPackageInstalls())
                }
            } catch (failure: Exception) {
                throw InstallerPermissionFixtureFailure(failure)
            }
            cancelUi = ActivityScenario.launch(MainActivity::class.java)
            NextInstallResults.clear()
            val apk = File(context.applicationInfo.sourceDir)
            check(apk.isFile && context.applicationInfo.splitSourceDirs.isNullOrEmpty()) {
                "Expected the test application's single installed APK"
            }
            val apkBytes = apk.length()
            check(apkBytes in 1L..(128L * 1024 * 1024)) {
                "Installed synthetic ARM64 fixture APK length out of fixture bounds: $apkBytes"
            }
            @Suppress("DEPRECATION")
            val oldInstallTime = context.packageManager.getPackageInfo(pkg, 0).lastUpdateTime
            val session = try {
                withContext(Dispatchers.IO) {
                    installer.createSession(PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
                        setAppPackageName(pkg)
                        setSize(apkBytes)
                        setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_REQUIRED)
                    }).also { id ->
                        realSession = id
                        installer.openSession(id).use { active ->
                            apk.inputStream().use { input ->
                                active.openWrite("base.apk", 0, apkBytes).use { out ->
                                    check(input.copyTo(out) == apkBytes)
                                    active.fsync(out)
                                }
                            }
                            val result = Intent(context, NextInstallReceiver::class.java).setPackage(pkg)
                            val sink = PendingIntent.getBroadcast(context, id, result,
                                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE)
                            active.commit(sink.intentSender)
                        }
                    }
                }
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                throw InstallerPackageSessionFailure(failure)
            }
            val pending = withTimeout(watchdogMillis(local = 12_000, hosted = 35_000)) {
                NextInstallResults.events.first { it?.sessionId == session }
            }
            checkNotNull(pending)
            assertEquals(PackageInstaller.STATUS_PENDING_USER_ACTION, pending.status)
            val confirm = checkNotNull(pending.confirmIntent)
            val systemInstaller = try {
                checkNotNull(confirm.component ?: confirm.resolveActivity(context.packageManager)).packageName.also {
                    check(it in setOf("com.android.packageinstaller", "com.google.android.packageinstaller",
                        "com.android.permissioncontroller", "com.google.android.permissioncontroller"))
                }
            } catch (failure: Exception) {
                throw InstallerSystemTargetFailure(failure)
            }
            assertEquals(UpdateInstallPermit.TUN_CLOSED, withContext(Dispatchers.Main) {
                WeaveVpnService.pauseForUpdate(context, session)
            })
            assertTrue("installer acknowledgement still exposes the old VPN route", route() == null)
            val guard = ConnectionGuard(context)
            assertEquals(UpdatePausePhase.PAUSED, guard.updatePausePhase(session))
            WeaveVpnService.resumeAfterFailedUpdate(context, session + 45)
            assertEquals("stale failure consumed a different session",
                UpdatePausePhase.PAUSED, guard.updatePausePhase(session))
            assertTrue(route() == null)

            val permit = UpdateInstallPermit.TUN_CLOSED
            assertTrue(withContext(Dispatchers.Main) {
                WeaveVpnService.canLaunchInstaller(context, session, permit)
            })
            checkNotNull(cancelUi).onActivity { it.startActivity(confirm) }
            withTimeout(watchdogMillis(local = 10_000, hosted = 30_000)) {
                while (instrumentation.uiAutomation.rootInActiveWindow?.packageName?.toString() != systemInstaller) delay(100)
            }
            // The real system modal is now in the foreground. Back never approves an install.
            shell("input keyevent KEYCODE_BACK")
            val failed = withTimeout(watchdogMillis(local = 10_000, hosted = 30_000)) {
                NextInstallResults.events.first { it?.sessionId == session && it.status != PackageInstaller.STATUS_PENDING_USER_ACTION }
            }
            assertEquals(PackageInstaller.STATUS_FAILURE_ABORTED, checkNotNull(failed).status)
            realSession = null
            @Suppress("DEPRECATION")
            val nowInstallTime = context.packageManager.getPackageInfo(pkg, 0).lastUpdateTime
            assertEquals("cancelled installation replaced the installed package", oldInstallTime, nowInstallTime)
            // No synthetic call here: only the actual OS receiver can authorize this reconnect.
            val newer = withTimeout(watchdogMillis(local = 30_000, hosted = 90_000)) {
                var next = route()
                while (next == null || next == old) { delay(150); next = route() }
                checkNotNull(next)
            }
            assertEquals("weave-tun-response", talk("198.51.100.23"))
            WeaveVpnService.resumeAfterFailedUpdate(context, session)
            assertEquals("late duplicate replaced the new tunnel", newer, route())

            val second = if (session == 211_001) 211_002 else 211_001
            assertEquals(UpdateInstallPermit.TUN_CLOSED, withContext(Dispatchers.Main) {
                WeaveVpnService.pauseForUpdate(context, second)
            })
            assertTrue(route() == null)
            WeaveVpnService.stop(context)
            withTimeout(8_000) {
                while (settings.hasResumableConnection() || guard.updatePausePhase(second) != null) delay(100)
            }
            WeaveVpnService.resumeAfterFailedUpdate(context, second)
            assertFalse(guard.canRecoverUpdatePause(second))
            assertTrue(route() == null)
        } finally {
            try {
                realSession?.let { runCatching { installer.abandonSession(it) } }
                if (route() != null || VpnRuntimeState.snapshot.value.state != ConnectionState.DISCONNECTED) disconnect()
                settings.setRoutingMode(mode)
                target?.let(settings::setDefaultRouteTarget) ?: settings.clearDefaultRouteTarget()
                fixture?.let(store::delete)
            } finally {
                try {
                    upstream.close()
                    pool.shutdownNow()
                    cancelUi?.close()
                } finally {
                    try {
                        restoreInstallAppOp?.let { oldMode ->
                            try {
                                check(shell("cmd appops set " + context.packageName + " REQUEST_INSTALL_PACKAGES " + oldMode).isEmpty())
                                check(installRequestAppOpMode(shell("cmd appops get " + context.packageName + " REQUEST_INSTALL_PACKAGES")) == oldMode)
                                check(!context.packageManager.canRequestPackageInstalls())
                            } catch (failure: Exception) {
                                throw InstallerPermissionRestoreFailure(failure)
                            }
                        }
                    } finally {
                        NextInstallResults.clear()
                        instrumentation.runOnMainSync { CoreClient.detach() }
                    }
                }
            }
        }
    }

    private suspend fun await(ready: (NetworkRecord) -> Boolean): NetworkRecord {
        var last = NetworkRecord()
        repeat(40) {
            last = api.networkRecord()
            if (ready(last)) return last
            delay(250)
        }
        throw AssertionError("rows missing: requests=${last.requests.map { it.host to it.outcome }} queries=${last.queries.map { it.name }}")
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

    private fun talk(address: String): String? = runCatching {
        Socket().use { client ->
            client.soTimeout = 8_000
            client.connect(InetSocketAddress(address, 443), 8_000)
            client.getOutputStream().write("weave-tun-probe\n".toByteArray())
            client.getOutputStream().flush()
            client.getInputStream().bufferedReader().readLine()
        }
    }.getOrNull()

    private fun serve(upstream: ServerSocket, launch: (Runnable) -> Unit) {
        while (!upstream.isClosed) {
            val client = runCatching { upstream.accept() }.getOrNull() ?: break
            launch(Runnable {
                runCatching {
                    client.use {
                        it.soTimeout = 5_000
                        val reader = it.getInputStream().bufferedReader()
                        val request = reader.readLine().orEmpty()
                        while (!reader.readLine().isNullOrEmpty()) { }
                        val output = it.getOutputStream()
                        when {
                            request.startsWith("CONNECT 198.51.100.99") ->
                                output.write("HTTP/1.1 502 Bad Gateway\r\n\r\n".toByteArray())
                            request.startsWith("CONNECT 198.51.100.23") -> {
                                output.write("HTTP/1.1 200 Connection Established\r\n\r\n".toByteArray())
                                output.flush()
                                if (reader.readLine() != null) output.write("weave-tun-response\n".toByteArray())
                            }
                            else -> output.write("HTTP/1.1 204 No Content\r\nConnection: close\r\n\r\n".toByteArray())
                        }
                        output.flush()
                    }
                }
            })
        }
    }
}
