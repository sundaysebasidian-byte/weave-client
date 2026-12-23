package io.weave.client.ui

import android.graphics.Bitmap
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.Surface
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import io.weave.client.R
import io.weave.client.core.hotspot.AccessState
import io.weave.client.core.hotspot.HotspotDevice
import io.weave.client.core.hotspot.HotspotProblem
import io.weave.client.core.hotspot.HotspotStage
import io.weave.client.core.hotspot.HotspotStatus
import io.weave.client.core.hotspot.HotspotWifi
import io.weave.client.data.HotspotSettings
import io.weave.client.ui.theme.WeaveTheme
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class HotspotSharePageUiTest {
    @get:Rule val compose = createComposeRule()
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    private class FakePort(var saved: HotspotSettings, var status: HotspotStatus) : HotspotAccessPort {
        val actions = mutableListOf<String>()
        var reloads = 0
        override suspend fun settings() = saved
        override suspend fun save(settings: HotspotSettings) { saved = settings }
        override suspend fun status(action: String?, mac: String?, blocked: Boolean): HotspotStatus {
            action?.let(actions::add)
            if (action == "block") status = status.copy(wifi = status.wifi?.copy(blocked = if (blocked) listOf(checkNotNull(mac)) else emptyList()))
            return status
        }
        override fun reload() { reloads++ }
    }

    private lateinit var state: HotspotPageState

    private fun show(port: FakePort, connected: Boolean = true) = compose.setContent {
        WeaveTheme {
            Surface {
                state = rememberHotspotPageState(port)
                LaunchedEffect(Unit) { state.watch(connected) }
                LazyColumn(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(9.dp)) {
                    hotspotSharePage(state, connected, supported = true) { "Exit" }
                }
            }
        }
    }

    private fun capture(name: String) {
        val output = File(context.getExternalFilesDir(null), "qa").apply { mkdirs() }
        File(output, "$name.png").outputStream().use {
            compose.onRoot().captureToImage().asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, 100, it)
        }
    }

    private fun reach(id: Int) = context.getString(id).also { compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasText(it)) }

    private val on = HotspotStatus(
        HotspotStage.ON, devices = listOf(HotspotDevice("02:00:00:00:00:01", "Tablet", "192.168.40.2"), HotspotDevice("02:00:00:00:00:02", null, "192.168.40.3")),
        upload = 12_400_000, download = 384_000_000, wifi = HotspotWifi("Demo Hotspot", "fixture-pass", 1, emptyList()), access = AccessState.SHIZUKU,
    )

    @Test fun runningHotspotShowsTheJoinCodeAndControlsItsDevices() {
        val port = FakePort(HotspotSettings(enabled = true), on)
        show(port)
        compose.onNodeWithText(context.getString(R.string.hs_on)).assertIsDisplayed()
        compose.onNodeWithText("Demo Hotspot").assertExists()
        capture("hotspot-on")
        compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("Tablet"))
        capture("hotspot-devices")
        compose.onAllNodes(hasText(context.getString(R.string.hs_block)))[0].performClick()
        compose.waitUntil(5_000) { "block" in port.actions }
        reach(R.string.hs_unblock)
        compose.onNodeWithText(context.getString(R.string.hs_blocked)).assertExists()
    }

    @Test fun missingAccessOffersOneNextStep() {
        val port = FakePort(HotspotSettings(enabled = true), HotspotStatus(HotspotStage.FAILED, HotspotProblem.NO_ACCESS))
        show(port)
        compose.onNodeWithText(context.getString(R.string.hs_get_shizuku)).assertIsDisplayed()
        capture("hotspot-access")
        port.status = HotspotStatus(HotspotStage.FAILED, HotspotProblem.NOT_ALLOWED, access = AccessState.SHIZUKU_ASK)
        val allow = context.getString(R.string.hs_allow)
        compose.waitUntil(5_000) { compose.onAllNodes(hasText(allow)).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText(allow).performClick()
        compose.waitUntil(5_000) { "ask" in port.actions }
    }

    @Test fun switchSavesFirstAndAsksForTheHotspot() {
        val port = FakePort(HotspotSettings(), HotspotStatus())
        show(port)
        capture("hotspot-off")
        compose.onNodeWithTag("hotspot-switch").performClick()
        compose.waitUntil(5_000) { port.actions == listOf("turn_on") }
        assertTrue(port.saved.enabled)
        compose.runOnIdle { state.exit(null, "group") }
        compose.waitUntil(5_000) { port.reloads == 1 }
        assertEquals("group", port.saved.groupId)
    }

    @Test fun passwordStaysHiddenWithoutAConnection() {
        show(FakePort(HotspotSettings(enabled = true), on), connected = false)
        compose.onNodeWithText(context.getString(R.string.share_connect_first)).assertIsDisplayed()
        compose.onNodeWithText("fixture-pass").assertDoesNotExist()
    }
}
