package io.weave.client.ui

import android.accessibilityservice.AccessibilityServiceInfo
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Rect
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.VpnService
import android.os.Build
import android.os.SystemClock
import android.os.UserManager
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.accessibility.AccessibilityNodeInfo
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import io.weave.client.MainActivity
import io.weave.client.R
import io.weave.client.core.vpn.WeaveStatusWidget
import io.weave.client.core.vpn.WeaveVpnService
import io.weave.client.data.RuntimeSettingsStore
import java.util.concurrent.FutureTask
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test

/** Posts the production notification with a synthetic connected timestamp, without starting a VPN. */
class ConnectedNotificationChooserTest {
    @get:Rule val compose = createEmptyComposeRule()
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrumentation.targetContext

    @Test fun systemActionOpensChooserOnceOnColdActivityAndWarmDelivery() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("weaveOfflineChooser") == "1")
        check(context.packageName == "io.weave.client.next.acceptance" && Build.VERSION.SDK_INT == 36 &&
            Build.HARDWARE == "ranchu" && context.getSystemService(UserManager::class.java).isSystemUser)
        assertOfflineWithoutVpn()
        val manager = context.getSystemService(NotificationManager::class.java)
        check(manager.areNotificationsEnabled() && manager.activeNotifications.isEmpty())
        check(onMain {
            Stage.values().filter { it != Stage.DESTROYED }.all { stage ->
                ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(stage).none { it is MainActivity }
            }
        })
        val settings = RuntimeSettingsStore(context)
        val language = settings.language()
        val initialTarget = settings.defaultRouteTarget()
        check(initialTarget == null)
        val detail = "Weave offline chooser fixture"
        val choose = context.getString(R.string.action_choose_exit)
        val disconnect = context.getString(R.string.action_disconnect)
        val connected = WeaveVpnService.connectionNotification(
            context, language, "已连接", detail, detail, System.currentTimeMillis(),
        )
        val idle = WeaveVpnService.connectionNotification(context, language, "正在连接", detail, null, 0L)
        assertEquals(listOf(choose, disconnect), connected.actions.map { it.title.toString() })
        assertEquals(listOf(disconnect), idle.actions.map { it.title.toString() })

        val lookup = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_NO_CREATE
        val open = Intent(context, MainActivity::class.java)
        WeaveStatusWidget.views(context)
        val widget = PendingIntent.getActivity(context, 1123, open, lookup)
        assertNotNull(widget)
        assertNotNull(connected.contentIntent)
        assertNotNull(connected.actions.last().actionIntent)
        assertEquals(PendingIntent.getActivity(context, 1108, open, lookup), connected.contentIntent)
        val chooser = connected.actions.first().actionIntent
        assertTrue(chooser.isActivity && chooser.isImmutable)
        assertEquals(PendingIntent.getActivity(context, 12, Intent(open).setAction(MainActivity.ACTION_CHOOSE_EXIT), lookup), chooser)
        assertEquals(4, setOf(chooser, widget, connected.contentIntent, connected.actions.last().actionIntent).size)
        assertEquals(PendingIntent.getService(context, 11, Intent(context, WeaveVpnService::class.java)
            .setAction(WeaveVpnService.ACTION_STOP), lookup), connected.actions.last().actionIntent)

        val picker = hasText(localizeWeaveText("默认出口", language)) and hasAnyAncestor(isDialog())
        val channel = connected.channelId
        val createChannel = manager.getNotificationChannel(channel) == null
        val tag = "offline-chooser"
        val id = 34012
        fun assertNoReplay() {
            compose.waitForIdle()
            compose.onNode(picker).assertDoesNotExist()
            assertNull(onMain { ViewModelProvider(checkNotNull(resumedActivity()))[AppViewModel::class.java].externalRequest.value })
            assertEquals(initialTarget, settings.defaultRouteTarget())
            assertOfflineWithoutVpn()
        }
        fun tapAndCheck(): MainActivity {
            manager.notify(tag, id, connected)
            compose.waitUntil(5_000) {
                manager.activeNotifications.singleOrNull { it.tag == tag && it.id == id }
                    ?.notification?.actions?.firstOrNull()?.actionIntent == chooser
            }
            clickNotificationAction(detail, choose)
            compose.waitUntil(15_000) { onMain { resumedActivity()?.intent?.action == MainActivity.ACTION_CHOOSE_EXIT } }
            compose.waitUntil(20_000) { compose.onAllNodes(picker).fetchSemanticsNodes().size == 1 }
            compose.onNode(picker).assertIsDisplayed()
            val activity = onMain { checkNotNull(resumedActivity()) }
            assertEquals(MainActivity.ACTION_CHOOSE_EXIT, onMain { activity.intent.action })
            assertEquals(initialTarget, settings.defaultRouteTarget())
            assertOfflineWithoutVpn()
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
            compose.waitUntil(10_000) { compose.onAllNodes(picker).fetchSemanticsNodes().isEmpty() }
            assertNoReplay()
            return activity
        }
        try {
            if (createChannel) manager.createNotificationChannel(
                NotificationChannel(channel, "Weave offline chooser", NotificationManager.IMPORTANCE_LOW),
            )
            val first = tapAndCheck()
            // Ordinary launcher delivery must not replay the preceding chooser action.
            context.startActivity(Intent.makeMainActivity(ComponentName(context, MainActivity::class.java))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            instrumentation.waitForIdleSync()
            compose.waitUntil(10_000) { onMain { resumedActivity() === first } }
            assertNoReplay()
            assertSame(first, tapAndCheck())
            onMain { first.recreate() }
            compose.waitUntil(15_000) { onMain { resumedActivity()?.let { it !== first } == true } }
            // Wait until the replacement activity owns the product navigation rather than its startup UI.
            val homeTab = localizeWeaveText("订阅", language)
            compose.waitUntil(15_000) { compose.onAllNodes(hasText(homeTab)).fetchSemanticsNodes().isNotEmpty() }
            assertNoReplay()
        } finally {
            manager.cancel(tag, id)
            if (createChannel) manager.deleteNotificationChannel(channel)
            onMain { resumedActivity()?.finish() }
        }
    }

    private fun assertOfflineWithoutVpn() {
        val network = context.getSystemService(ConnectivityManager::class.java)
        check(network.activeNetwork == null && VpnService.prepare(context) != null)
        @Suppress("DEPRECATION")
        check(network.allNetworks.none { network.getNetworkCapabilities(it)?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true })
    }

    private fun resumedActivity() = ActivityLifecycleMonitorRegistry.getInstance()
        .getActivitiesInStage(Stage.RESUMED).filterIsInstance<MainActivity>().singleOrNull()

    private fun <T> onMain(block: () -> T): T {
        val task = FutureTask(block)
        instrumentation.runOnMainSync(task)
        return task.get()
    }

    private fun clickNotificationAction(marker: String, title: String) {
        val automation = instrumentation.uiAutomation
        val service = automation.serviceInfo
        val originalFlags = service.flags
        service.flags = originalFlags or AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS or
            AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
        automation.serviceInfo = service
        var sawSystemUi = false
        var sawMarker = false
        var sawRow = false
        var expansionRequested = false
        try {
            automation.executeShellCommand("cmd statusbar expand-notifications").close()
            val deadline = SystemClock.uptimeMillis() + 22_000
            while (SystemClock.uptimeMillis() < deadline) {
                val roots = shadeRoots()
                sawSystemUi = sawSystemUi || roots.isNotEmpty()
                val matches = roots.map { root ->
                    boundedTree(root) { it.isVisibleToUser && matchesMarker(it, marker) }
                }
                if (matches.any { it == null }) {
                    SystemClock.sleep(150)
                    continue
                }
                val anchors = matches.filterNotNull().flatten().distinct()
                sawMarker = sawMarker || anchors.isNotEmpty()
                val rows = anchors.mapNotNull { anchor ->
                    lineage(anchor).firstOrNull { node ->
                        node.packageName == SYSTEM_UI &&
                            resourceName(node) == "expandableNotificationRow"
                    }
                }.distinct()
                val row = rows.singleOrNull()
                if (row != null) {
                    sawRow = true
                    val labels = boundedTree(row) { node ->
                        node.isVisibleToUser && (node.text?.toString()?.trim() == title ||
                            node.contentDescription?.toString()?.trim() == title)
                    }
                    if (labels == null) {
                        SystemClock.sleep(150)
                        continue
                    }
                    val actions = labels.mapNotNull { label ->
                        val ancestry = lineage(label).toList()
                        val rowIndex = ancestry.indexOf(row)
                        if (rowIndex <= 0) return@mapNotNull null
                        ancestry.take(rowIndex).firstOrNull { node ->
                            node.packageName == SYSTEM_UI && node.isVisibleToUser &&
                                node.isEnabled && node.isClickable && hasBounds(node)
                        }
                    }.distinct()
                    if (actions.size == 1) {
                        tap(actions.single())
                        return
                    }
                    if (actions.isEmpty() && !expansionRequested) {
                        if (row.actionList.contains(AccessibilityNodeInfo.AccessibilityAction.ACTION_EXPAND) &&
                            row.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_EXPAND.id)
                        ) {
                            expansionRequested = true
                        } else {
                            val button = boundedTree(row) { node ->
                                resourceName(node) == "expand_button" &&
                                    node.isVisibleToUser && node.isEnabled && node.isClickable && hasBounds(node)
                            }?.distinct()?.singleOrNull()
                            if (button != null) {
                                tap(button)
                                expansionRequested = true
                            }
                        }
                    }
                }
                SystemClock.sleep(150)
            }
            val layout = shadeRoots().take(6)
                .map { describeShade(it, marker, title) }.joinToString(" / ")
            val control = runCatching { probePlainNotification() }
                .fold({ it.toString() }, { "error:${it.javaClass.simpleName}" })
            throw AssertionError(
                "Synthetic notification action unavailable: systemUi=$sawSystemUi, " +
                    "marker=$sawMarker, row=$sawRow, expansionRequested=$expansionRequested; " +
                    "shadeBeforeCancel=$layout; plainSameChannelVisible=$control",
            )
        } finally {
            service.flags = originalFlags
            automation.serviceInfo = service
        }
    }

    /** Diagnostic only: a plain notification in the same guest, app and channel cannot pass the test. */
    private fun probePlainNotification(): Boolean {
        val manager = context.getSystemService(NotificationManager::class.java)
        val marker = "Weave plain notification control"
        val tag = "offline-chooser-plain-control"
        val id = 34013
        val channel = WeaveVpnService.CONNECTION_NOTIFICATION_CHANNEL_ID
        return try {
            manager.notify(tag, id, android.app.Notification.Builder(context, channel)
                .setSmallIcon(R.drawable.ic_stat_weave)
                .setContentTitle(marker)
                .build())
            val deadline = SystemClock.uptimeMillis() + 8_000
            while (SystemClock.uptimeMillis() < deadline) {
                if (shadeRoots().any { root ->
                        boundedTree(root) { it.isVisibleToUser && matchesMarker(it, marker) }
                            ?.isNotEmpty() == true
                    }) return true
                SystemClock.sleep(200)
            }
            false
        } finally {
            manager.cancel(tag, id)
        }
    }

    private companion object {
        const val SYSTEM_UI = "com.android.systemui"
        const val NODE_LIMIT = 384
    }

    private fun shadeRoots(): List<AccessibilityNodeInfo> {
        val automation = instrumentation.uiAutomation
        return (sequenceOf(automation.rootInActiveWindow) + automation.windows.asSequence().map { it.root })
            .filterNotNull().filter { it.packageName == SYSTEM_UI }.distinct().take(9).toList()
            .takeIf { it.size <= 8 }.orEmpty()
    }

    private fun resourceName(node: AccessibilityNodeInfo): String? =
        node.viewIdResourceName?.substringAfterLast('/')

    private fun hasBounds(node: AccessibilityNodeInfo): Boolean =
        !Rect().also(node::getBoundsInScreen).isEmpty

    private fun lineage(node: AccessibilityNodeInfo): Sequence<AccessibilityNodeInfo> =
        generateSequence(node) { it.parent }.take(24)

    private fun matchesMarker(node: AccessibilityNodeInfo, marker: String): Boolean =
        sequenceOf(node.text, node.contentDescription).filterNotNull().any { value ->
            val needle = value.indexOf(marker)
            val end = needle + marker.length
            needle >= 0 &&
                (needle == 0 || !value[needle - 1].isLetterOrDigit()) &&
                (end == value.length || !value[end].isLetterOrDigit())
        }

    /** Fail closed if any part of this bounded search is not inspected. */
    private fun boundedTree(
        root: AccessibilityNodeInfo,
        matches: (AccessibilityNodeInfo) -> Boolean,
    ): List<AccessibilityNodeInfo>? {
        val pending = ArrayDeque<AccessibilityNodeInfo>()
        pending.add(root)
        val seen = HashSet<AccessibilityNodeInfo>()
        val result = ArrayList<AccessibilityNodeInfo>()
        var discovered = 1
        while (pending.isNotEmpty()) {
            val node = pending.removeFirst()
            if (!seen.add(node)) continue
            if (node.packageName == SYSTEM_UI && matches(node)) result.add(node)
            if (node.childCount > NODE_LIMIT - discovered) return null
            for (index in 0 until node.childCount) {
                node.getChild(index)?.let { pending.add(it); discovered++ }
            }
        }
        return result
    }

    /** Only layout and synthetic match flags are retained, never the contents of other rows. */
    private fun describeShade(root: AccessibilityNodeInfo, marker: String, title: String): String {
        val pending = ArrayDeque<AccessibilityNodeInfo>()
        pending.add(root)
        val ids = linkedSetOf<String>()
        var visited = 0
        var markerNodes = 0
        var visibleMarkers = 0
        var actionNodes = 0
        while (pending.isNotEmpty() && visited < 150) {
            val node = pending.removeFirst()
            visited++
            node.viewIdResourceName?.substringAfterLast('/')?.let { ids.add(it) }
            if (node.text?.contains(marker) == true || node.contentDescription?.contains(marker) == true) {
                markerNodes++
                if (node.isVisibleToUser) visibleMarkers++
            }
            if (node.text?.toString().equals(title, ignoreCase = true)) actionNodes++
            for (index in 0 until node.childCount) node.getChild(index)?.let { pending.add(it) }
        }
        return "nodes=$visited,allMarkers=$markerNodes,visibleMarkers=$visibleMarkers," +
            "actionLabels=$actionNodes,ids=${ids.take(45)}"
    }

    private fun tap(node: AccessibilityNodeInfo) {
        val bounds = Rect().also(node::getBoundsInScreen)
        check(!bounds.isEmpty)
        val down = SystemClock.uptimeMillis()
        for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
            val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action,
                bounds.exactCenterX(), bounds.exactCenterY(), 0)
            try {
                event.source = InputDevice.SOURCE_TOUCHSCREEN
                check(instrumentation.uiAutomation.injectInputEvent(event, true))
            } finally { event.recycle() }
        }
    }
}
