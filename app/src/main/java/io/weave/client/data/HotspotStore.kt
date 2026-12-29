package io.weave.client.data

import android.content.Context
import android.provider.Settings
import io.weave.client.routing.NodeRef

/** How the phone's own hotspot leaves. No exit means the same way as the phone. */
internal data class HotspotSettings(
    val enabled: Boolean = false,
    val node: NodeRef? = null,
    val groupId: String? = null,
    /** Bytes per second in each direction for all devices together; zero is unlimited. */
    val limit: Long = 0,
)

internal class HotspotStore(context: Context) {
    private val app = context.applicationContext

    /** An unreadable file means off: it must not keep the VPN itself from connecting. */
    fun read(): HotspotSettings = try {
        val saved = app.crossProcessPreferences(PREFERENCES)
        val subscription = saved.getString(NODE_SOURCE, null)
        val node = saved.getString(NODE_ID, null)
        HotspotSettings(
            enabled = saved.getBoolean(ENABLED, false),
            node = if (subscription != null && node != null) NodeRef(subscription, node) else null,
            groupId = saved.getString(GROUP, null),
            limit = saved.getLong(LIMIT, 0).coerceIn(0, MAX_LIMIT),
        )
    } catch (_: Exception) {
        HotspotSettings()
    }

    fun write(settings: HotspotSettings) {
        require(settings.node == null || settings.groupId == null)
        require(settings.limit == 0L || settings.limit in MIN_LIMIT..MAX_LIMIT)
        check(app.crossProcessPreferences(PREFERENCES).edit()
            .putBoolean(ENABLED, settings.enabled)
            .putString(NODE_SOURCE, settings.node?.subscriptionId)
            .putString(NODE_ID, settings.node?.nodeId)
            .putString(GROUP, settings.groupId)
            .putLong(LIMIT, settings.limit)
            .commit())
    }

    /**
     * Remembers that the hotspot was on, so that it returns after a reconnect or a crash of `:vpn`,
     * but not long after the user disconnected and never after a reboot.
     */
    fun rememberOn(on: Boolean, closing: Boolean = false) {
        val edit = app.crossProcessPreferences(PREFERENCES).edit()
        val session = HotspotSessionPolicy.remember(on, closing, ::bootCount, System::currentTimeMillis)
        if (session != null) edit.putString(SESSION, session) else edit.remove(SESSION)
        edit.commit()
    }

    fun shouldReturn(now: Long = System.currentTimeMillis()): Boolean = runCatching {
        val saved = app.crossProcessPreferences(PREFERENCES).getString(SESSION, null)
        HotspotSessionPolicy.canReturn(saved, now, ::bootCount)
    }.getOrDefault(false)

    private fun bootCount() = Settings.Global.getInt(app.contentResolver, Settings.Global.BOOT_COUNT, -1)

    companion object {
        private const val SESSION = "session"
        const val PREFERENCES = "hotspot_v1"
        const val MIN_LIMIT = 16L * 1024
        const val MAX_LIMIT = 1024L * 1024 * 1024
        private const val ENABLED = "enabled"
        private const val NODE_SOURCE = "node_source"
        private const val NODE_ID = "node_id"
        private const val GROUP = "group"
        private const val LIMIT = "limit"
    }
}


/** Return only when we can prove the saved session belongs to the current boot. */
internal object HotspotSessionPolicy {
    private const val RETURN_WINDOW_MS = 10 * 60_000L

    fun remember(on: Boolean, closing: Boolean, boot: () -> Int, now: () -> Long): String? {
        if (!on) return null
        val bootId = runCatching(boot).getOrDefault(-1)
        if (bootId < 0) return null
        return "$bootId:${if (closing) now() else 0}"
    }

    fun canReturn(saved: String?, now: Long, boot: () -> Int): Boolean = runCatching {
        val (savedBoot, closedAt) = checkNotNull(saved).split(':')
        val bootId = boot()
        bootId >= 0 && savedBoot.toInt() == bootId &&
            (closedAt == "0" || now - closedAt.toLong() in 0..RETURN_WINDOW_MS)
    }.getOrDefault(false)
}
