package io.weave.client.core.control

import android.Manifest
import android.app.NotificationManager
import android.os.Build
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.weave.client.core.diagnostics.PacketCapture
import io.weave.client.core.ipc.CoreIpc
import io.weave.client.data.AppControlStore
import io.weave.client.data.ProfileStorage
import io.weave.client.data.crossProcessPreferences
import io.weave.client.onEmulator
import io.weave.client.watchdogMillis
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import org.json.JSONException
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AppControlStoreTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val store = AppControlStore(context)

    // These tests replace saved limits, so they only run where there is nothing of the user's.
    @Before fun isolated() {
        assumeTrue(onEmulator())
        store.reset()
        store.saveUsage(emptyMap())
    }

    @After fun clean() {
        store.reset()
        store.saveUsage(emptyMap())
    }

    @Test fun limitsAlertsAndUsageAreStoredApart() {
        val app = AppControl("fixture.one", offScreen = true, limitBytes = 1L shl 30, stopAtLimit = false)
        store.put(app)
        store.setNodeAlerts(true)
        store.saveUsage(mapOf("fixture.one" to SavedUsage("2027-03", 9, 80)))
        assertEquals(AppControlBook(listOf(app), nodeAlerts = true), AppControlStore(context).book())
        assertEquals(mapOf("fixture.one" to SavedUsage("2027-03", 9, 80)), store.usage())
        store.remove("fixture.one")
        assertEquals(AppControlBook(emptyList(), nodeAlerts = true), store.book())
        assertThrows(IllegalArgumentException::class.java) { store.put(AppControl("fixture.one")) }
        assertThrows(IllegalArgumentException::class.java) { store.put(AppControl(context.packageName, offScreen = true)) }
    }

    /** A network callback creates the limits while a connection attempt holds the profile lock and waits for them. */
    @Test fun creatingTheLimitsNeverWaitsForTheProfileLock() {
        val created = CountDownLatch(1)
        val scope = CoroutineScope(Dispatchers.Default)
        try {
            ProfileStorage.access(context) {
                thread(isDaemon = true) {
                    AppControlRuntime(context, scope, network = { null }, control = { null })
                    created.countDown()
                }
                assertTrue("Creating the limits took the profile lock", created.await(5, TimeUnit.SECONDS))
            }
        } finally {
            scope.cancel()
        }
    }

    @Test fun oneDamagedRowKeepsTheOthersAndBlocksItsApp() {
        store.put(AppControl("fixture.good", metered = true))
        context.crossProcessPreferences(AppControlStore.CONTROLS).edit().putString("app:fixture.bad", "?").commit()
        val book = store.book()
        assertEquals(listOf("fixture.bad", "fixture.good"), book.apps.map { it.packageName })
        assertTrue(book.apps[0].damaged && book.apps[0].offScreen && book.apps[0].metered)
        assertFalse(book.apps[1].damaged)
    }

    @Test fun coreStatusIsParsedAndCrossesProcesses() {
        val status = CoreControlStatus.parse("""{"apps":[{"uid":10123,"counted":50,"used":60,"limit":0,"blocked":true,"refused":3}],
            "unknown":2,"nodes":[{"name":"n","failed":5,"hosts":3,"firstAt":1,"lastAt":2,"answeredAt":0}]}""")
        assertEquals(mapOf(10_123 to 50L), status.counted)
        assertEquals(setOf(10_123), status.blocked)
        assertEquals(listOf(NodeFailure("n", 5, 3, 1, 2, 0)), status.nodes)
        assertTrue(CoreControlStatus.parse("""{"apps":null,"unknown":0,"nodes":null}""").nodes.isEmpty())
        val live = LiveControls(mapOf("a" to LiveControl(1, true, 2, usageKnown = true),
            "b" to LiveControl(3, false, 0)), 4, enforced = false)
        assertEquals(live, CoreIpc.decodeControls(CoreIpc.encodeControls(live)))
        val oldBundle = CoreIpc.encodeControls(live).apply { remove("usageKnown") }
        assertEquals(live.copy(apps = live.apps.mapValues { it.value.copy(usageKnown = false) }), CoreIpc.decodeControls(oldBundle))
        val malformed = CoreIpc.encodeControls(live).apply { putBooleanArray("usageKnown", booleanArrayOf(true)) }
        assertNull(CoreIpc.decodeControls(malformed))
        assertNull(CoreIpc.decodeControls(CoreIpc.encodeControls(null)))
    }

    @Test fun captureStatusNamesWhyItEnded() {
        fun json(reason: String) = JSONObject("""{"running":false,"uid":10123,"startedAt":1,"endedAt":2,"packets":3,"bytes":4,
            "dropped":0,"unknown":0,"limitBytes":5,"limitSeconds":6,"reason":"$reason"}""")
        for (end in PacketCapture.End.entries) assertEquals(end, PacketCapture.parse(json(end.code)).end)
        assertNull(PacketCapture.parse(json("")).end)
        assertThrows(JSONException::class.java) { PacketCapture.parse(JSONObject("{}")) }
    }

    @Test fun remindersUseTheirOwnChannelAndARecoveredNodeIsWithdrawn() {
        if (Build.VERSION.SDK_INT >= 33) InstrumentationRegistry.getInstrumentation().uiAutomation
            .grantRuntimePermission(context.packageName, Manifest.permission.POST_NOTIFICATIONS)
        val manager = context.getSystemService(NotificationManager::class.java)
        val alerts = AppAlerts(context)
        // Android 16 adds its own summary to a group of notifications, in the same channel.
        fun shown() = manager.activeNotifications.filter {
            it.notification.channelId == AppAlerts.CHANNEL && it.notification.flags and android.app.Notification.FLAG_GROUP_SUMMARY == 0
        }
        fun await(count: Int) {
            repeat((watchdogMillis(local = 5_000, hosted = 60_000) / 100).toInt()) { if (shown().size == count) return; Thread.sleep(100) }
            assertEquals(count, shown().size)
        }
        try {
            alerts.limit(LimitAlert("fixture.one", 80, 8, 10, false))
            alerts.limit(LimitAlert("fixture.one", 100, 10, 10, true))
            alerts.node(NodeFailure("weave:abcdefgh:Fixture node", 6, 3, 1, 2, 0))
            await(2)
            val node = shown().first { it.tag.startsWith("node:") }.notification.extras.getCharSequence("android.title").toString()
            assertTrue(node, "Fixture node" in node && "abcdefgh" !in node)
            alerts.nodeRecovered("weave:abcdefgh:Fixture node")
            await(1)
        } finally {
            shown().forEach { manager.cancel(it.tag, it.id) }
        }
    }
}
