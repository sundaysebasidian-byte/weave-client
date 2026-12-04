package io.weave.client.core.vpn

import android.content.Context
import androidx.test.platform.app.InstrumentationRegistry
import io.weave.client.R
import io.weave.client.core.ipc.CoreIpc
import io.weave.client.domain.WeaveLanguage
import org.junit.Assert.*
import org.junit.Test

class AlwaysOnPolicyDeviceTest {
    @Test fun stateDistinguishesAlwaysOnFromLockdownAndUnknown() {
        for (always in listOf(true, false, null)) {
            val bundle = CoreIpc.encodeState(VpnRuntimeSnapshot(), false, always)
            assertEquals(always, CoreIpc.decodeState(bundle).systemAlwaysOn)
        }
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
}
