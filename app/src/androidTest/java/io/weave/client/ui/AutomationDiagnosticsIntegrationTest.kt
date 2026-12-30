package io.weave.client.ui

import android.content.ContextWrapper
import android.content.res.Configuration
import android.graphics.Rect
import android.view.ViewGroup
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import io.weave.client.data.TrustedLanStore
import io.weave.client.data.crossProcessPreferences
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
import java.util.Locale
import java.util.UUID
import kotlin.math.roundToInt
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

    @Test fun malformedEncryptedTrustPinCannotGrantWifiOrHotspotScope() {
        val root = File(context.cacheDir, "trusted-malformed-" + UUID.randomUUID()).canonicalFile
        val app = object : ContextWrapper(context) {
            override fun getApplicationContext(): android.content.Context = this
            override fun getApplicationInfo() = ApplicationInfo(baseContext.applicationInfo).apply { dataDir = root.path }
            override fun getNoBackupFilesDir() = File(root, "no_backup")
        }
        try {
            val share = TrustedLanStore(app)
            val pause = TrustedLanStore(app, forPause = true)
            val epoch = io.weave.client.data.ProfileStorage.restoreEpoch(app)
            val prefs = app.crossProcessPreferences(TrustedLanStore.PREFERENCES)
            val seal = io.weave.client.security.AndroidKeystoreSecretBox()
            fun put(payload: org.json.JSONObject) {
                val cipher = seal.encrypt(payload.toString().encodeToByteArray(), "weave.trusted-wifi.v1".encodeToByteArray())
                assertTrue(prefs.edit().putString("trusted_wifi", cipher).commit())
            }
            fun wifi() = org.json.JSONObject().put("epoch", epoch).put("ssid", "FixtureWiFi")
                .put("bssid", "02:00:00:00:00:42").put("security", 2)
            put(wifi().put("security", "2"))
            assertEquals(io.weave.client.data.TrustedLanPolicy(true), share.policy())
            put(wifi().put("scope", "hotspot"))
            assertEquals(io.weave.client.data.TrustedLanPolicy(true), share.policy())
            put(wifi().put("scope", "unknown"))
            assertEquals(io.weave.client.data.TrustedLanPolicy(true), share.policy())
            share.pin(requireNotNull(TrustedWifiId.from("FixtureWiFi", "02:00:00:00:00:42", 2)))
            assertNotNull(share.policy().wifi)
            share.pinHotspot()
            assertTrue(share.policy().hotspotOnly)
            assertThrows(IllegalStateException::class.java) { pause.pinHotspot() }
            assertFalse(pause.policy().restricted)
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

    @Test fun defaultLiveAndAppReadsShareOnlyExactSocketOwners() {
        if (android.os.Build.VERSION.SDK_INT < 29) return
        fun row(
            id: String, mode: String = "normal", address: String = "192.0.2.2",
            protocol: String = "tcp", uid: Int = 0, type: String = "Tun",
        ) = JSONObject().put("id", id).put("start", "2026-01-01T00:00:00Z").put("metadata", JSONObject()
            .put("type", type).put("network", protocol).put("uid", uid).put("dnsMode", mode)
            .put("sourceIP", "192.0.2.1").put("sourcePort", "4444")
            .put("destinationIP", address).put("destinationPort", "443"))
        val sniffed = row("sniffed")
        sniffed.getJSONObject("metadata").put("host", "example.com")
        val body = JSONObject().put("connections", JSONArray()
            .put(sniffed)
            .put(row("mapped", "redir-host"))
            .put(row("literal", protocol = "udp"))
            .put(row("failed", address = "192.0.2.3"))
            .put(row("missing", "fake-ip", ""))
            .put(row("rewritten", "fake-ip"))
            .put(row("native", "fake-ip", "", uid = 10123))
            .put(row("other", uid = 10124))
            .put(row("share", type = "Mixed"))
            .put(row("invalid", address = "example.com"))
            .put(row("wildcard", address = "0.0.0.0")))
        val cache = ConnectionOwnerCache()
        val queried = mutableListOf<Int>()
        fun lookup(all: Boolean) = cache.reader(kotlin.coroutines.EmptyCoroutineContext, all) { protocol, from, to ->
            queried += protocol
            assertEquals("192.0.2.1", from.address.hostAddress)
            assertEquals(4444, from.port)
            assertEquals(443, to.port)
            if (to.address.hostAddress == "192.0.2.3") throw SecurityException()
            assertEquals("192.0.2.2", to.address.hostAddress)
            10123
        }
        val live = CoreApi.parseConnections(body, liveTable = true, lookup = lookup(false))
        val owned = CoreApi.parseConnections(body, owner = 10123, lookup = lookup(true))
        assertEquals(listOf("mapped", "literal", "native"), owned.connections.map { it.id })
        assertEquals(live.connections.filter { it.uid == 10123 }, owned.connections)
        assertEquals(listOf(6, 17, 6), queried)
        assertEquals(7, live.connections.count { it.uid == 0 })
    }

    @Test fun existingFakeSocketsRequireVpnAndExactEndpointsOnBothReads() = kotlinx.coroutines.runBlocking {
        if (android.os.Build.VERSION.SDK_INT < 30) return@runBlocking
        val cache = ConnectionOwnerCache(7)
        fun row(id: String, host: String, source: String = "192.0.2.1") =
            JSONObject().put("id", id).put("start", "2026-01-01T00:00:00Z").put("metadata", JSONObject()
                .put("type", "Tun").put("network", "tcp").put("uid", 0).put("dnsMode", "fake-ip")
                .put("host", host).put("sourceIP", source).put("sourcePort", "4444")
                .put("destinationIP", "192.0.2.33").put("destinationPort", "443"))
        val data = JSONObject().put("connections", JSONArray()
            .put(row("before", "example.com")).put(row("reused", "other.example.com"))
            .put(row("missing", "missing.example.com")).put(row("wrong-family", "example.com", "2001:db8::1"))
            .put(row("old", "example.com", "192.0.2.3")).put(row("new", "EXAMPLE.COM", "192.0.2.3")))
        val requests = mutableListOf<String>()
        fun read(vpn: Boolean, uid: Int? = null) = CoreApi.parseConnections(data, liveTable = true, owner = uid,
            lookup = cache.reader(coroutineContext, uid != null, { vpn }) { protocol, source, destination ->
                assertEquals(6, protocol)
                assertEquals("192.0.2.1", source.address.hostAddress)
                assertEquals(4444, source.port)
                assertEquals(443, destination.port)
                val ip = requireNotNull(destination.address.hostAddress)
                requests.add(ip)
                if (ip == "198.18.0.10") 10123 else 10124
            })
        assertTrue(read(true).connections.all { it.uid == 0 })
        assertTrue(requests.isEmpty())
        cache.loadAnswers {
            fun query(name: String, ip: String) = JSONObject().put("name", name).put("at", 1L)
                .put("seq", ip.last().digitToInt()).put("type", "A").put("source", "fakeip")
                .put("outcome", "answered").put("answers", JSONArray().put(ip))
            NetworkRecord.parse(JSONObject().put("enabled", true).put("queries", JSONArray()
                .put(query("example.com", "198.18.0.10")).put(query("other.example.com", "198.18.0.11"))))
        }
        assertTrue(read(false).connections.all { it.uid == 0 })
        assertEquals(listOf(10123, 10124, 0, 0, 0, 0), read(true).connections.map { it.uid })
        assertEquals(listOf("before"), read(true, 10123).connections.map { it.id })
        assertTrue(read(false, 10123).connections.isEmpty())
        assertEquals(listOf("198.18.0.10", "198.18.0.11"), requests)
        cache.stop()
        assertTrue(read(true, 10123).connections.isEmpty())
    }

    @Test fun groupReadsCountAndShareAndOnlyShowsMissingCoverage() {
        val group = androidx.compose.runtime.mutableStateOf(SocketGroup(10123, "Fixture", 4, 4, 10, 20, 5))
        compose.setContent { WeaveTheme { SocketGroupRow(group.value, 120.0) {} } }
        compose.onNodeWithContentDescription(context.getString(R.string.auto_socket_count, 4), substring = true, useUnmergedTree = true).assertExists()
        compose.onNodeWithContentDescription(context.getString(R.string.auto_traffic_share, 25), substring = true, useUnmergedTree = true).assertExists()
        compose.onNodeWithText("4", useUnmergedTree = true).assertIsDisplayed()
        compose.onNodeWithText(context.getString(R.string.library_measured, 4, 4)).assertDoesNotExist()
        compose.runOnIdle { group.value = group.value.copy(measured = 3) }
        compose.onNodeWithText(context.getString(R.string.library_measured, 3, 4)).assertIsDisplayed()
    }

    @Test fun applyingTimerReturnsToHomeOnlyAfterSuccess() {
        val shown = androidx.compose.runtime.mutableStateOf(true)
        compose.setContent {
            WeaveTheme {
                if (shown.value) ConnectionActionsDialog(ConnectionState.CONNECTED, { shown.value = false }, {}, {}) { token, minutes ->
                    if (token == null) {
                        assertEquals(-1, minutes)
                        "fixture" to 0L
                    } else {
                        assertEquals("fixture", token)
                        assertEquals(30, minutes)
                        token to 1_800_000L
                    }
                }
            }
        }
        compose.onNodeWithText(context.getString(R.string.power_timer)).performScrollTo().performClick()
        compose.waitUntil(8000) { compose.onAllNodesWithTag("power-apply").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("power-apply").performClick()
        compose.runOnIdle { assertFalse(shown.value) }
        compose.onNodeWithTag("power-apply").assertDoesNotExist()
        compose.onNodeWithTag("connection-actions-records").assertDoesNotExist()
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

    @Test fun widgetFitsAtLargeFontInAllLanguages() {
        val languages = listOf("zh-CN", "zh-TW", "en", "de", "es", "fr", "ja", "ko", "hi", "ar", "ru")
        compose.runOnUiThread {
            val previous = VpnRuntimeState.snapshot.value
            val exit = VpnRuntimeState.exitName.value
            val rates = VpnRuntimeState.rates.value
            try {
                for (tag in languages) {
                    val config = Configuration(context.resources.configuration).apply {
                        setLocale(Locale.forLanguageTag(tag))
                        fontScale = 1.5f
                    }
                    val app = context.createConfigurationContext(config)
                    fun dp(size: Int) = (size * app.resources.displayMetrics.density).roundToInt()
                    fun exact(size: Int) = View.MeasureSpec.makeMeasureSpec(dp(size), View.MeasureSpec.EXACTLY)
                    fun render(width: Int): ViewGroup {
                        val widget = WeaveStatusWidget.views(app, wide = width >= 220, narrow = width < 152)
                            .apply(app, FrameLayout(app)) as ViewGroup
                        widget.layoutDirection = config.layoutDirection
                        widget.measure(exact(width), exact(110))
                        widget.layout(0, 0, dp(width), dp(110))
                        for (id in listOf(R.id.widget_status, R.id.widget_choose, R.id.widget_speed,
                            R.id.widget_exit, R.id.widget_mode)) {
                            val label = widget.findViewById<TextView>(id)
                            if (label.visibility != View.VISIBLE) continue
                            val layout = requireNotNull(label.layout)
                            val hint = "$tag $width $id"
                            if (id == R.id.widget_status || id == R.id.widget_exit || id == R.id.widget_speed) {
                                assertEquals(hint, 1, layout.lineCount)
                            }
                            assertTrue(hint, layout.height <= label.height)
                            assertEquals(hint, label.text.length, layout.getLineEnd(layout.lineCount - 1))
                            for (index in 0 until layout.lineCount) {
                                assertEquals(hint, 0, layout.getEllipsisCount(index))
                                assertTrue("$hint '${label.text}' ${layout.getLineWidth(index)} > ${label.width}", layout.getLineWidth(index) <= label.width + 1)
                            }
                        }
                        return widget
                    }
                    VpnRuntimeState.update(ConnectionState.CONNECTED)
                    VpnRuntimeState.exitChanged(VpnRuntimeState.snapshot.value.revision, "Fixture", 512L to 1024000L)
                    for (width in listOf(110, 152, 220)) {
                        val root = render(width)
                        fun bounds(id: Int): Rect {
                            val view = root.findViewById<View>(id)
                            return Rect(0, 0, view.width, view.height).also { root.offsetDescendantRectToMyCoords(view, it) }
                        }
                        if (width == 110) assertEquals(app.getString(R.string.widget_on),
                            root.findViewById<TextView>(R.id.widget_status).text.toString())
                        val status = bounds(R.id.widget_status)
                        val dot = bounds(R.id.widget_dot)
                        val name = bounds(R.id.widget_exit)
                        val speed = bounds(R.id.widget_speed)
                        val rtl = config.layoutDirection == View.LAYOUT_DIRECTION_RTL
                        fun start(rect: Rect) = if (rtl) root.width - rect.right else rect.left
                        assertTrue(kotlin.math.abs(status.centerY() - dot.centerY()) <= 1)
                        assertTrue(start(dot) < start(status))
                        assertTrue(kotlin.math.abs(start(name) - start(status)) <= 1)
                        assertEquals(start(name), start(speed))
                        assertTrue(status.bottom <= name.top && name.bottom <= speed.top)
                        assertTrue(bounds(R.id.widget_power).height() >= dp(48))
                    }
                    VpnRuntimeState.pauseForWifi("Fixture")
                    assertEquals(app.getString(R.string.widget_paused),
                        render(110).findViewById<TextView>(R.id.widget_status).text.toString())
                    VpnRuntimeState.update(ConnectionState.CONNECTING)
                    assertEquals(app.getString(R.string.widget_wait),
                        render(110).findViewById<TextView>(R.id.widget_status).text.toString())
                    render(152)
                    VpnRuntimeState.update(ConnectionState.DISCONNECTED)
                    assertEquals(app.getString(R.string.widget_off),
                        render(110).findViewById<TextView>(R.id.widget_status).text.toString())
                    render(220)
                }
            } finally {
                VpnRuntimeState.update(ConnectionState.DISCONNECTED)
                VpnRuntimeState.mirror(previous)
                VpnRuntimeState.exitChanged(previous.revision, exit, rates)
            }
        }
    }

    @Test fun structuredLogTimeAndLegacyPayloadShareTheSameExportFilter() {
        val text = "[UDP] 192.0.2.1:1024 --> example.com:53 match Domain(example.com) using DIRECT"
        val clock = java.time.Clock.fixed(java.time.Instant.parse("2026-01-01T17:30:00Z"), java.time.ZoneId.of("America/Los_Angeles"))
        val event = JSONObject().put("level", "warn").put("message", text).put("time", "17:30:00")
            .put("fields", JSONObject().put("fixture", "192.0.2.1"))
        val legacy = JSONObject().put("type", "info").put("payload", text).put("time", "10:00:00")
        val lines = listOfNotNull(parseCoreLogLine(event, clock), parseCoreLogLine(legacy, clock))
        assertEquals(
            "09:30:00 [warning] udp port=53 rule=Domain route=direct\n[info] udp port=53 rule=Domain route=direct\n",
            diagnosticLog(lines),
        )
        assertNull(parseCoreLogLine(event.put("time", "09:30:00\nforged"), clock)?.time)
        assertNull(parseCoreLogLine(event.put("message", JSONObject())))
    }

    @Test fun trustedSwitchShowsTheSelectedAccessPointOnlyWhenEnabled() {
        val enabled = androidx.compose.runtime.mutableStateOf(true)
        val title = context.getString(R.string.auto_trust)
        compose.setContent {
            WeaveTheme {
                GuardSwitchRow(title, enabled.value, { enabled.value = it },
                    supporting = if (enabled.value) "FixtureWiFi" else null)
            }
        }
        compose.onNodeWithText(title).assertIsOn().assertTextContains("FixtureWiFi").performClick()
        compose.onNodeWithText(title).assertIsOff()
        compose.onNodeWithText("FixtureWiFi").assertDoesNotExist()
    }

    @Test fun wifiNotificationOffersConnectOnlyForAppOwnedPauses() {
        fun actions(managed: Boolean) = WeaveVpnService.connectionNotification(
            context, io.weave.client.domain.WeaveLanguage.ENGLISH,
            context.getString(R.string.auto_paused), null, null, 0,
            canDisconnect = !managed, pausedOnWifi = true,
        ).actions.orEmpty().map { it.title.toString() }
        val connect = context.getString(R.string.action_connect)
        assertEquals(listOf(connect, context.getString(R.string.action_disconnect)), actions(false))
        assertFalse(connect in actions(true))
    }

    @Test fun trafficFiltersKeepTheNodeAxisLast() {
        val file = File.createTempFile("axis", ".tmp", context.cacheDir)
        val archive = TrafficArchive(file)
        val day = TrafficArchive.today()
        try {
            val current = requireNotNull(archive.configure(7, day, true).consent)
            val id = UUID.nameUUIDFromBytes("fixture".encodeToByteArray()).toString()
            archive.append(current.token, day, day, mapOf(
                TrafficKey(EvidenceAxis.NODE, id) to TrafficCount(17, 9, 1),
                TrafficKey(EvidenceAxis.ROUTE, "PROXY") to TrafficCount(17, 9, 1),
                TrafficKey(EvidenceAxis.RULE, "MATCH") to TrafficCount(17, 9, 1),
            ))
            compose.setContent { WeaveTheme { TrafficEvidenceScreen(archive, {}, {}) } }
            compose.waitUntil(8000) {
                runCatching { compose.onNodeWithTag("traffic-retention-7").assertIsSelected() }.isSuccess
            }
            compose.onNodeWithTag("traffic-history-list").performScrollToKey("filters")
            val filters = listOf("total", "ROUTE", "RULE", "NODE").map { hasTestTag("traffic-axis-$it") }
            val nodes = compose.onAllNodes(filters.reduce { left, right -> left or right })
            nodes.assertCountEquals(4)
            filters.forEachIndexed { index, matcher -> nodes[index].assert(matcher) }
            nodes[3].performClick().assertIsSelected()
        } finally { archive.configure(0, day) }
    }

    @Test fun failedDiagnosticDraftCanRetryWithoutPublishingOrOpeningPicker() {
        val attempts = java.util.concurrent.atomic.AtomicInteger()
        val notices = java.util.concurrent.atomic.AtomicInteger()
        val error = context.getString(R.string.power_failed)
        compose.setContent {
            WeaveTheme {
                androidx.compose.runtime.CompositionLocalProvider(LocalDialogNotice provides WeaveNotice { message ->
                    if (message == error) notices.incrementAndGet()
                }) {
                    DiagnosticExportButton(R.string.auto_logs, "fixture.txt", "text/plain") {
                        if (attempts.getAndIncrement() == 0) throw IllegalStateException("PRIVATE_FAILURE")
                        "safe retry draft"
                    }
                }
            }
        }
        val export = compose.onNodeWithText(context.getString(R.string.auto_logs))
        export.performClick()
        compose.waitUntil(8000) { notices.get() == 1 }
        compose.onNodeWithTag("export-preview").assertDoesNotExist()
        compose.waitUntil(8000) { runCatching { export.assertIsEnabled() }.isSuccess }
        export.performClick()
        compose.waitUntil(8000) { compose.onAllNodesWithTag("export-preview").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("export-preview").assertTextContains("safe retry draft")
        compose.onNodeWithText("PRIVATE_FAILURE", substring = true).assertDoesNotExist()
        org.junit.Assert.assertEquals(2, attempts.get())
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
