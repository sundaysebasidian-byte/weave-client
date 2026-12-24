package io.weave.client.core.hotspot

import android.net.VpnService
import android.os.Build
import android.os.ParcelFileDescriptor
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import io.weave.client.MainActivity
import io.weave.client.core.ipc.CoreClient
import io.weave.client.core.vpn.VpnRuntimeState
import io.weave.client.core.vpn.WeaveVpnService
import io.weave.client.data.HotspotSettings
import io.weave.client.data.HotspotStore
import io.weave.client.data.RuntimeSettingsStore
import io.weave.client.domain.ConnectionState
import io.weave.client.domain.RoutingMode
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/** The shell account of the test stands in for Shizuku; both run the helper with the same rights. */
class HotspotShareDeviceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext

    private fun shell(command: String): String =
        ParcelFileDescriptor.AutoCloseInputStream(instrumentation.uiAutomation.executeShellCommand(command))
            .bufferedReader().use { it.readText() }

    private fun startHelper() {
        val script = java.io.File(context.getExternalFilesDir(null), "hotspot.sh")
        script.writeText(HotspotAccess.rootCommand(context) + "\n")
        shell("sh ${script.path}")
    }

    private fun helperPid() = shell("pidof weave_hotspot").trim()

    private suspend fun await(what: String, seconds: Long = 40, condition: (HotspotStatus) -> Boolean): HotspotStatus {
        var last: HotspotStatus? = null
        val deadline = System.nanoTime() + seconds * 1_000_000_000
        while (System.nanoTime() < deadline) {
            last = CoreClient.hotspot()
            if (last != null && condition(last)) return last
            delay(250)
        }
        throw AssertionError("$what: ${last?.stage} ${last?.problem} ${last?.code}")
    }

    private fun upstream() = Regex("Current upstream interface\\(s\\): \\[?([^]\\n]*)").find(shell("dumpsys tethering"))?.groupValues?.get(1)

    private suspend fun assertContained(event: String) {
        val seen = mutableSetOf<String>()
        repeat(25) {
            seen += upstream().orEmpty()
            delay(200)
        }
        assertTrue("$event must not open the physical network: $seen", seen.all { it.isBlank() || it == "null" || it.startsWith("testtun") })
    }

    @Test fun hotspotRunsBehindTheCoreAndSurvivesItsHelper() = runBlocking {
        val arguments = InstrumentationRegistry.getArguments()
        assumeTrue(arguments.getString("isolatedVpnTest") == "true" && HotspotShare.supported)
        check(Build.HARDWARE == "ranchu" && Build.MODEL.startsWith("sdk_gphone"))
        assumeTrue("Grant the disposable emulator's VPN consent", VpnService.prepare(context) == null)
        val settings = RuntimeSettingsStore(context)
        val previousMode = settings.routingMode()
        settings.setRoutingMode(RoutingMode.DIRECT)
        val store = HotspotStore(context)
        store.write(HotspotSettings(enabled = true))
        try {
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                scenario.onActivity { WeaveVpnService.start(it) }
                try {
                    val connected = withTimeout(30_000) {
                        VpnRuntimeState.snapshot.first { it.state == ConnectionState.CONNECTED || it.state == ConnectionState.ERROR }
                    }
                    assertEquals(connected.message, ConnectionState.CONNECTED, connected.state)
                    CoreClient.hotspot("turn_on")
                    startHelper()
                    val on = await("The hotspot did not start") { it.stage == HotspotStage.ON }
                    assertTrue("The join code needs a name", !on.wifi?.ssid.isNullOrBlank())
                    assertTrue("Android must use a Weave interface, not ${upstream()}", upstream().orEmpty().startsWith("testtun"))

                    // As from the system settings: the hotspot stays off until the user asks again.
                    shell("su 0 cmd wifi stop-softap")
                    await("Turning the hotspot off elsewhere was not noticed") { it.stage != HotspotStage.ON }
                    delay(3_000)
                    assertTrue("The hotspot must stay off", CoreClient.hotspot()?.stage != HotspotStage.ON)
                    CoreClient.hotspot("turn_on")
                    await("The hotspot did not start again") { it.stage == HotspotStage.ON }
                    assertTrue(upstream().orEmpty().startsWith("testtun"))

                    val first = helperPid()
                    assertTrue("The helper must be running", first.isNotEmpty())
                    shell("kill -9 $first")
                    assertContained("Losing the helper")
                    startHelper()
                    await("A new helper did not take over") { it.stage == HotspotStage.ON && it.problem == null }
                    assertTrue(upstream().orEmpty().startsWith("testtun"))

                    // A reload replaces the core's listeners while the interfaces stay.
                    WeaveVpnService.reload(context)
                    delay(1_000)
                    withTimeout(30_000) { VpnRuntimeState.snapshot.first { it.state == ConnectionState.CONNECTED } }
                    await("The hotspot did not survive a reload") { it.stage == HotspotStage.ON }

                    // The helper outlives `:vpn` just long enough to turn the hotspot off.
                    shell("run-as ${context.packageName} kill -9 ${shell("pidof ${context.packageName}:vpn").trim()}")
                    assertContained("Losing the VPN process")
                    withTimeout(40_000) { while (CoreClient.hotspot()?.stage == null) delay(500) }
                    assertEquals(ConnectionState.CONNECTED, VpnRuntimeState.snapshot.value.state)
                } finally {
                    WeaveVpnService.stop(context)
                    withTimeout(15_000) { VpnRuntimeState.snapshot.first { it.state == ConnectionState.DISCONNECTED } }
                }
                withTimeout(20_000) { while (helperPid().isNotEmpty()) delay(200) }
                assertTrue("Disconnecting must turn the hotspot off", upstream().isNullOrBlank() || upstream() == "null")
            }
        } finally {
            store.write(HotspotSettings())
            settings.setRoutingMode(previousMode)
        }
    }
}
