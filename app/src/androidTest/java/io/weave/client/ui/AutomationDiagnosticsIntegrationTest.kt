package io.weave.client.ui

import android.content.ContextWrapper
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import io.weave.client.data.TrustedLanStore
import android.view.View
import android.widget.FrameLayout
import android.widget.TextView
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import io.weave.client.R
import io.weave.client.core.diagnostics.*
import io.weave.client.core.ipc.AutomationAccess
import io.weave.client.core.ipc.CoreIpc
import io.weave.client.core.ipc.TaskerStatusAccess
import io.weave.client.core.vpn.*
import io.weave.client.domain.ConnectionState
import io.weave.client.ui.theme.WeaveTheme
import java.io.File
import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class AutomationDiagnosticsIntegrationTest {
    @get:Rule val compose = createComposeRule()
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Test fun wifiPauseHasIndependentEncryptedCrossProcessStorage() {
        val root = File(context.cacheDir, "trusted-" + UUID.randomUUID()).canonicalFile
        val app = object : ContextWrapper(context) {
            override fun getApplicationContext(): android.content.Context = this
            override fun getApplicationInfo() = ApplicationInfo(baseContext.applicationInfo).apply { dataDir = root.path }
            override fun getNoBackupFilesDir() = File(root, "no_backup")
        }
        val link = requireNotNull(TrustedWifiId.from("FixtureWiFi", "02:00:00:00:00:42", 2))
        try {
            val share = TrustedLanStore(app)
            share.pinHotspot()
            val pause = TrustedLanStore(app, forPause = true)
            assertFalse(pause.policy().restricted)
            pause.pin(link)
            assertEquals(link, TrustedLanStore(app, forPause = true).policy().wifi)
            val xml = File(root, "shared_prefs/${TrustedLanStore.PAUSE_PREFERENCES}.xml").readText()
            assertFalse(xml.contains(link.ssid))
            assertFalse(xml.contains(link.bssid))
            assertTrue(share.policy().hotspotOnly)
            pause.clear()
            assertFalse(TrustedLanStore(app, forPause = true).policy().restricted)
            assertTrue(share.policy().hotspotOnly)
        } finally { root.deleteRecursively() }
    }

    @Test fun controlHasSeparateExactGrantAndRejectsUnpairedCalls() {
        val uri = AutomationAccess.uri(context)
        assertNotEquals(TaskerStatusAccess.uri(context).authority, uri.authority)
        val info = requireNotNull(context.packageManager.resolveContentProvider(
            requireNotNull(uri.authority), PackageManager.GET_URI_PERMISSION_PATTERNS))
        assertFalse(info.exported)
        val pattern = requireNotNull(info.uriPermissionPatterns).single()
        assertTrue(pattern.match("/control"))
        assertFalse(pattern.match("/control/other"))
        assertThrows(SecurityException::class.java) {
            context.contentResolver.call(uri, "exit", "group.invalid", null)
        }
    }

    @Test fun enablingAndRemovingNodeHistoryPreservesLegacyRouteTotals() {
        val file = File.createTempFile("node-stats", ".tmp", context.cacheDir)
        try {
            val day = TrafficArchive.today()
            val archive = TrafficArchive(file)
            val old = UUID.randomUUID()
            file.writeText("$old|7\n$day|ROUTE|PROXY|17|9|1\n")
            assertFalse(requireNotNull(archive.read(day).consent).nodes)
            val key = TrafficKey(EvidenceAxis.NODE, UUID.nameUUIDFromBytes("fixture".encodeToByteArray()).toString())
            val counts = mapOf(key to TrafficCount(17, 9, 1))
            val current = requireNotNull(archive.configure(7, day, true).consent)
            archive.append(old, day, day, counts)
            assertEquals(1, archive.read(day).days.size)
            archive.append(current.token, day, day, counts)
            assertEquals(2, TrafficArchive(file).read(day).days.size)
            assertEquals(TrafficCount(17, 9, 1), archive.read(day).totals()[day])
            archive.configure(7, day, false)
            archive.append(current.token, day, day, counts)
            assertEquals(EvidenceAxis.ROUTE, archive.read(day).days.single().key.axis)
        } finally { file.delete() }
    }

    @Test fun liveTableUsesLargerBoundWithExplicitOverflow() {
        val items = JSONArray()
        repeat(4120) { items.put(JSONObject().put("id", "flow-$it")) }
        val snapshot = CoreApi.parseConnections(JSONObject().put("connections", items), liveTable = true)
        assertEquals(4096, snapshot.connections.size)
        assertEquals(24, snapshot.uninspected)
        items.getJSONObject(4119).put("metadata", JSONObject().put("uid", 10123))
        val owner = CoreApi.parseConnections(JSONObject().put("connections", items), owner = 10123)
        assertEquals("flow-4119", owner.connections.single().id)
        assertEquals(0, owner.uninspected)
    }

    @Test fun countdownKeepsCancelAndDisconnectWhileRespectingSystemOwnership() {
        val cancel = android.app.PendingIntent.getBroadcast(context, 4901,
            android.content.Intent("io.weave.fixture.CANCEL").setPackage(context.packageName),
            android.app.PendingIntent.FLAG_IMMUTABLE)
        try {
            val deadline = android.os.SystemClock.elapsedRealtime() + 1_800_000
            fun notification(managed: Boolean) = WeaveVpnService.connectionNotification(
                context, io.weave.client.domain.WeaveLanguage.ENGLISH, "已连接", null, "Fixture",
                System.currentTimeMillis(), canDisconnect = !managed, deadline = deadline, cancelTimer = cancel,
            )
            val session = notification(false)
            assertTrue(session.extras.getBoolean(android.app.Notification.EXTRA_SHOW_CHRONOMETER))
            assertTrue(session.extras.getBoolean(android.app.Notification.EXTRA_CHRONOMETER_COUNT_DOWN))
            assertEquals(cancel, session.actions.first().actionIntent)
            assertEquals(context.getString(R.string.action_disconnect), session.actions.last().title.toString())
            val managed = notification(true)
            assertFalse(managed.extras.getBoolean(android.app.Notification.EXTRA_CHRONOMETER_COUNT_DOWN))
            assertFalse(managed.actions.any { it.actionIntent == cancel })
        } finally { cancel.cancel() }
    }

    @Test fun timerAndPauseCrossIpcWithoutNetworkIdentifiers() {
        val state = VpnRuntimeSnapshot(ConnectionState.CONNECTING, disconnectAt = 321000, trustedPause = true)
        val restored = CoreIpc.decodeState(CoreIpc.encodeState(state, false, false))
        assertTrue(restored.trustedPause)
        assertEquals(321000L, restored.disconnectAt)
    }

    @Test fun widgetShowsSpeedAndExitForBothWidths() {
        compose.runOnUiThread {
            val previous = VpnRuntimeState.snapshot.value
            val exit = VpnRuntimeState.exitName.value
            val rates = VpnRuntimeState.rates.value
            try {
                VpnRuntimeState.update(ConnectionState.CONNECTED)
                VpnRuntimeState.exitChanged(VpnRuntimeState.snapshot.value.revision, "Fixture", 512L to 1024L)
                for (wide in listOf(false, true)) {
                    val root = WeaveStatusWidget.views(context, wide).apply(context, FrameLayout(context))
                    assertEquals("Fixture", root.findViewById<TextView>(R.id.widget_exit).text.toString())
                    assertTrue(root.findViewById<TextView>(R.id.widget_speed).text.isNotBlank())
                    assertTrue(root.findViewById<View>(R.id.widget_route).hasOnClickListeners())
                }
            } finally {
                VpnRuntimeState.update(ConnectionState.DISCONNECTED)
                VpnRuntimeState.mirror(previous)
                VpnRuntimeState.exitChanged(previous.revision, exit, rates)
            }
        }
    }

    @Test fun logPreviewNeverIncludesRawContent() {
        compose.setContent {
            WeaveTheme {
                DiagnosticExportButton(R.string.auto_logs, "test.txt", "text/plain") {
                    diagnosticLog(listOf(CoreLogLine("warning", "timeout alice@example.com 192.0.2.1")))
                }
            }
        }
        compose.onNodeWithText(context.getString(R.string.auto_logs)).performClick()
        compose.waitUntil(8000) { compose.onAllNodesWithTag("export-preview").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("export-preview").assertTextContains("[warning] timeout", substring = true)
        compose.onNodeWithText("alice", substring = true).assertDoesNotExist()
    }
}
