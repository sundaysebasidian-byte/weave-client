package io.weave.client.core.vpn

import android.content.Intent
import android.provider.Settings
import io.weave.client.domain.ConnectionState

/** Home-screen and Quick Settings shortcuts use the same ownership decision. */
internal enum class VpnShortcutAction {
    CONNECT, DISCONNECT, SYSTEM_SETTINGS;

    companion object {
        fun forSession(state: ConnectionState, systemManaged: Boolean): VpnShortcutAction = when {
            systemManaged -> SYSTEM_SETTINGS
            state == ConnectionState.CONNECTED || state == ConnectionState.CONNECTING -> DISCONNECT
            else -> CONNECT
        }
    }
}

internal fun systemVpnSettingsIntent(): Intent =
    Intent(Settings.ACTION_VPN_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
