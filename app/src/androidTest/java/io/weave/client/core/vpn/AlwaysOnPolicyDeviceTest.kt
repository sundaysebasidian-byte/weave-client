package io.weave.client.core.vpn

import android.app.PendingIntent
import android.content.Context
import android.provider.Settings
import androidx.test.platform.app.InstrumentationRegistry
import io.weave.client.R
import io.weave.client.core.ipc.CoreIpc
import io.weave.client.domain.ConnectionState
import io.weave.client.domain.WeaveLanguage
import org.junit.Assert.*
import org.junit.Test

class AlwaysOnPolicyDeviceTest {
    @Test fun stateDistinguishesAlwaysOnFromLockdownAndUnknown() {
        for (always in listOf(true, false, null)) {
            val bundle = CoreIpc.encodeState(VpnRuntimeSnapshot(), false, always)
            assertEquals(always, CoreIpc.decodeState(bundle).systemAlwaysOn)
            assertFalse(CoreIpc.decodeState(bundle).systemManagedSession)
        }
        val legacy = VpnRuntimeSnapshot(state = ConnectionState.CONNECTED, systemManagedSession = true)
        val connected = CoreIpc.decodeState(CoreIpc.encodeState(legacy, lockdown = null))
        assertNull(connected.systemAlwaysOn)
        assertTrue(connected.systemManagedSession)
        val disconnected = CoreIpc.decodeState(CoreIpc.encodeState(
            legacy.copy(state = ConnectionState.DISCONNECTED), lockdown = null,
        ))
        assertFalse(disconnected.systemManagedSession)
        val stale = CoreIpc.encodeState(legacy, lockdown = null).apply { putString("state", "DISCONNECTED") }
        assertFalse(CoreIpc.decodeState(stale).systemManagedSession)
    }

    @Test fun notificationOnlyOffersDisconnectForUserControlledConnections() {
        val context: Context = InstrumentationRegistry.getInstrumentation().targetContext
        val disconnect = context.getString(R.string.action_disconnect)
        for (canDisconnect in listOf(true, false)) {
            val notification = WeaveVpnService.connectionNotification(context, WeaveLanguage.fromSystem(),
                "已连接", null, null, 1L, canDisconnect)
            assertEquals(canDisconnect, notification.actions.orEmpty().any { it.title.toString() == disconnect })
        }
    }

    @Test fun quickSettingsAndWidgetChooseSettingsForASystemManagedSession() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        for (state in ConnectionState.entries) {
            assertEquals(VpnShortcutAction.SYSTEM_SETTINGS, VpnShortcutAction.forSession(state, true))
        }
        assertEquals(VpnShortcutAction.DISCONNECT, VpnShortcutAction.forSession(ConnectionState.CONNECTED, false))
        assertEquals(VpnShortcutAction.CONNECT, VpnShortcutAction.forSession(ConnectionState.ERROR, false))
        val intent = systemVpnSettingsIntent()
        assertEquals(Settings.ACTION_VPN_SETTINGS, intent.action)
        val pending = WeaveStatusWidget.powerPendingIntent(context, VpnShortcutAction.SYSTEM_SETTINGS)
        assertTrue(pending.isActivity && pending.isImmutable)
        assertEquals(PendingIntent.getActivity(context, 23, intent,
            PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE), pending)
        assertFalse(WeaveStatusWidget.powerPendingIntent(context, VpnShortcutAction.DISCONNECT).isActivity)
    }
}
