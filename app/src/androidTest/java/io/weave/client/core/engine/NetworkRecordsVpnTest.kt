package io.weave.client.core.engine

import android.app.PendingIntent
import android.content.Context
import android.content.pm.ApplicationInfo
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
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import org.json.JSONObject
import java.util.Locale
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
import org.junit.FixMethodOrder
import org.junit.runners.MethodSorters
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
private class InstallerPermissionRetirementEvidenceFailure(cause: Throwable) : IllegalStateException(null, cause)

/** Only the exact managed virtual fixture can defer this one test-app grant to
 * provider instance deletion. An ordinary external emulator owner instead
 * preconfigures and retires its fixture permission outside instrumentation. */
private class ManagedVirtualInstallerEvidence private constructor(private val dir: File) {
    private val index = File(dir, "phase-index.json")
    private var lastIndex: ByteArray? = null
    private val files = linkedMapOf<String, JSONObject>()
    private var sequence = 0
    private fun readBounded(file: File, max: Int): ByteArray {
        check(file.isFile && !Files.isSymbolicLink(file.toPath()) && file.length() in 1L..max.toLong())
        return file.inputStream().use { it.readBytes() }.also { check(it.size <= max) }
    }
    private fun fresh(name: String, data: ByteArray): File {
        check(name.matches(Regex("[A-Za-z0-9_.-]+")) && name != "." && name != "..")
        val f = File(dir, name)
        check(f.canonicalFile.parentFile == dir.canonicalFile && f.createNewFile())
        FileOutputStream(f).use { out -> out.write(data); out.fd.sync() }
        check(readBounded(f, 65_536).contentEquals(data))
        return f
    }
    private fun publish() {
        val prior = lastIndex
        if (prior == null) check(!index.exists() && !Files.isSymbolicLink(index.toPath()))
        else check(readBounded(index, 65_536).contentEquals(prior))
        val roster = JSONObject()
        files.forEach { (name, pin) -> roster.put(name, pin) }
        val bytes = JSONObject().put("schema", "weave-managed-direct-phase-index-v1")
            .put("success", false).put("files", roster).toString().toByteArray(Charsets.UTF_8)
        val tmp = fresh("installer-phase-index.pending", bytes)
        Files.move(tmp.toPath(), index.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        lastIndex = bytes
        check(readBounded(index, 65_536).contentEquals(bytes))
    }
    private fun evidence(name: String, value: JSONObject) {
        val bytes = value.toString().toByteArray(Charsets.UTF_8)
        check(name !in files && bytes.isNotEmpty() && bytes.size < 65_536)
        fresh(name, bytes)
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") {
            "%02x".format(Locale.ROOT, it.toInt() and 255)
        }
        files[name] = JSONObject().put("bytes", bytes.size).put("sha256", digest)
        publish()
    }
    fun stage(name: String) {
        check(name in setOf("scope-admitted", "permission-verified", "apk-size-verified",
            "session-pending", "tunnel-paused", "system-confirm-visible", "system-cancel-verified",
            "recovered-tunnel-verified", "manual-stop-verified") && sequence < 16)
        evidence("installer-stage-%02d.json".format(Locale.ROOT, sequence++),
            JSONObject().put("schema", "weave-managed-installer-stage-v1").put("stage", name)
                .put("elapsedMs", android.os.SystemClock.elapsedRealtime()))
    }
    fun retirement(original: String, observed: String, established: Boolean) {
        check(original in setOf("ignore", "deny", "default", "foreground") &&
            (observed == "allow" || !established && observed == original))
        evidence("installer-grant-provider-retirement.json",
            JSONObject().put("scope", "weave-managed-virtual-installer-grant-retirement-v1")
                .put("app", "io.weave.client.next").put("deviceForm", "VIRTUAL").put("androidApi", 36)
                .put("originalMode", original).put("observedMode", observed)
                .put("permissionEstablished", established).put("restoredInProcess", false)
                .put("retirementOwner", "Firebase Test Lab virtual instance deletion"))
    }
    // The pinned outer runner writes its own terminal index after this method
    // returns. On process death our nonpassing partial index instead survives
    // for the existing failure collector; it can never qualify successful admission.
    fun retirePartial() {
        val bytes = lastIndex ?: return
        check(readBounded(index, 65_536).contentEquals(bytes) && index.delete() && !index.exists())
        lastIndex = null
    }
    companion object {
        private const val CURRENT = "io.weave.client.core.engine.NetworkRecordsVpnTest#updateCancellationResumesOnlyTheRetiredAppTunnel"
        private val before = setOf(
            "io.weave.client.core.engine.NetworkRecordsVpnTest#realTunTrafficIsRecordedDiagnosedAndForgotten",
        )
        fun admit(context: Context): ManagedVirtualInstallerEvidence? {
            if (android.provider.Settings.System.getString(context.contentResolver, "firebase.test.lab") != "true") return null
            val instrumentation = InstrumentationRegistry.getInstrumentation()
            val args = InstrumentationRegistry.getArguments()
            check(onEmulator() && Build.HARDWARE == "ranchu" && Build.VERSION.SDK_INT == 36 &&
                Build.SUPPORTED_ABIS.firstOrNull() == "arm64-v8a" &&
                context.packageName == "io.weave.client.next" &&
                instrumentation.context.packageName == "io.weave.client.next.test" &&
                instrumentation.javaClass.name == "androidx.test.runner.AndroidJUnitRunner" &&
                android.os.Process.myUid() == context.applicationInfo.uid &&
                context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0 &&
                args.keySet() == setOf("isolatedVpnTest", "weaveHostedSlowTiming") &&
                args.getString("isolatedVpnTest") == "true" && args.getString("weaveHostedSlowTiming") == "1")
            val external = checkNotNull(context.getExternalFilesDir(null)).canonicalFile
            val dir = File(external, "qa/managed-direct-arm/vpn")
            check(dir.isDirectory && dir.canonicalFile == dir.absoluteFile)
            val lifecycle = File(dir, "phase-lifecycle.txt")
            check(lifecycle.isFile && !Files.isSymbolicLink(lifecycle.toPath()) && lifecycle.length() in 1L..65_536L)
            val seen = lifecycle.readLines().map { line ->
                val fields = line.split('|')
                check(fields.size == 4 && fields[2].toIntOrNull()?.let { it >= 0 } == true && fields[3] == "0")
                fields[0] to fields[1]
            }
            val expected = before.flatMap { listOf(it to "before", it to "after") }.toSet() + (CURRENT to "before")
            check(seen.size == expected.size && seen.toSet() == expected) {
                "Actual installer case must follow the retired original NetworkRecords case"
            }
            return ManagedVirtualInstallerEvidence(dir).also { it.stage("scope-admitted") }
        }
    }
}

/** Opt-in like MihomoVpnServiceIntegrationTest: an isolated emulator, a local proxy, no real destination. */
@RunWith(AndroidJUnit4::class)
@FixMethodOrder(MethodSorters.NAME_ASCENDING)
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
        var managedInstallerOriginalMode: String? = null
        var managedInstallerGrantEstablished = false
        var managedEvidence: ManagedVirtualInstallerEvidence? = null
        val installer = context.packageManager.packageInstaller
        fun shell(command: String): String =
            android.os.ParcelFileDescriptor.AutoCloseInputStream(instrumentation.uiAutomation.executeShellCommand(command))
                .bufferedReader().use { it.readText().trim() }
        instrumentation.runOnMainSync { CoreClient.attach(context) }
        try {
            managedEvidence = ManagedVirtualInstallerEvidence.admit(context)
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
                if (managedEvidence != null) check(!context.packageManager.canRequestPackageInstalls()) {
                    "Expected fresh managed virtual install permission"
                }
                if (!context.packageManager.canRequestPackageInstalls()) {
                    check(managedEvidence != null) {
                        "External disposable fixture owner must arrange and retire install permission outside this process"
                    }
                    val appOp = shell("cmd appops get " + pkg + " REQUEST_INSTALL_PACKAGES")
                    val previous = checkNotNull(installRequestAppOpMode(appOp))
                    // A pre-existing allow with an effective denial indicates a different policy.
                    // Never try to override a UID/owner/system policy, even on this guest.
                    check(previous != "allow")
                    managedInstallerOriginalMode = previous
                    check(shell("cmd appops set " + pkg + " REQUEST_INSTALL_PACKAGES allow").isEmpty())
                    check(installRequestAppOpMode(shell("cmd appops get " + pkg + " REQUEST_INSTALL_PACKAGES")) == "allow")
                    check(context.packageManager.canRequestPackageInstalls())
                    managedInstallerGrantEstablished = true
                    managedEvidence?.stage("permission-verified")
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
            managedEvidence?.stage("apk-size-verified")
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
            managedEvidence?.stage("session-pending")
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
            managedEvidence?.stage("tunnel-paused")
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
            managedEvidence?.stage("system-confirm-visible")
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
            managedEvidence?.stage("system-cancel-verified")
            // No synthetic call here: only the actual OS receiver can authorize this reconnect.
            val newer = withTimeout(watchdogMillis(local = 30_000, hosted = 90_000)) {
                var next = route()
                while (next == null || next == old) { delay(150); next = route() }
                checkNotNull(next)
            }
            assertEquals("weave-tun-response", talk("198.51.100.23"))
            WeaveVpnService.resumeAfterFailedUpdate(context, session)
            assertEquals("late duplicate replaced the new tunnel", newer, route())
            managedEvidence?.stage("recovered-tunnel-verified")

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
            managedEvidence?.stage("manual-stop-verified")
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
                        managedInstallerOriginalMode?.let { oldMode ->
                            try {
                                // Android's storage service kills this app UID when this
                                // AppOp leaves allow. The exact disposable FTL virtual
                                // instance is the retirement owner, not this process.
                                val finalMode = checkNotNull(installRequestAppOpMode(
                                    shell("cmd appops get " + context.packageName + " REQUEST_INSTALL_PACKAGES")))
                                check(finalMode == "allow" || (!managedInstallerGrantEstablished && finalMode == oldMode))
                                if (managedInstallerGrantEstablished) check(context.packageManager.canRequestPackageInstalls())
                                checkNotNull(managedEvidence).retirement(
                                    oldMode, finalMode, managedInstallerGrantEstablished)
                            } catch (failure: Exception) {
                                throw InstallerPermissionRetirementEvidenceFailure(failure)
                            }
                        }
                    } finally {
                        try {
                            NextInstallResults.clear()
                            instrumentation.runOnMainSync { CoreClient.detach() }
                        } finally {
                            managedEvidence?.retirePartial()
                        }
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
