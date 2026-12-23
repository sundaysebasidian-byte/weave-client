package io.weave.client.data

import android.content.Context
import io.weave.client.core.control.AppControl
import io.weave.client.core.control.AppControlBook
import io.weave.client.core.control.SavedUsage

/** Limits are written by the UI process and usage only by `:vpn`, so they live in two files. */
internal class AppControlStore(context: Context) {
    private val app = context.applicationContext

    /** Throws when the file itself is unreadable. A single bad row comes back as damaged instead. */
    fun book(): AppControlBook {
        val saved = app.crossProcessPreferences(CONTROLS).all
        return AppControlBook(
            saved.filterKeys { it.startsWith(APP) }.map { (key, value) -> AppControl.decode(key.removePrefix(APP), value) }
                .sortedBy { it.packageName },
            nodeAlerts = saved[NODE_ALERTS] == true,
        )
    }

    fun put(control: AppControl) {
        require(control.active && !control.damaged && control.packageName != app.packageName)
        val saved = app.crossProcessPreferences(CONTROLS).all.keys
        val key = APP + control.packageName
        check(key in saved || saved.count { it.startsWith(APP) } < MAX_APPS) { "Too many limited apps" }
        check(app.crossProcessPreferences(CONTROLS).edit().putString(key, control.encode()).commit())
    }

    fun remove(packageName: String) {
        check(app.crossProcessPreferences(CONTROLS).edit().remove(APP + packageName).commit())
    }

    fun setNodeAlerts(on: Boolean) {
        check(app.crossProcessPreferences(CONTROLS).edit().putBoolean(NODE_ALERTS, on).commit())
    }

    /** Replaces an unreadable file. */
    fun reset() {
        check(app.crossProcessPreferences(CONTROLS).edit().clear().commit())
    }

    /** Lost usage starts over instead of keeping an app blocked for a reason nobody can see. */
    fun usage(): Map<String, SavedUsage> = try {
        app.crossProcessPreferences(USAGE).all.mapNotNull { (key, value) -> SavedUsage.decode(value)?.let { key to it } }.toMap()
    } catch (_: Exception) {
        emptyMap()
    }

    fun saveUsage(rows: Map<String, SavedUsage>) {
        val edit = app.crossProcessPreferences(USAGE).edit().clear()
        rows.forEach { (name, row) -> edit.putString(name, row.encode()) }
        check(edit.commit())
    }

    companion object {
        const val CONTROLS = "app_controls_v1"
        const val USAGE = "app_control_usage_v1"
        const val MAX_APPS = 100
        private const val APP = "app:"
        private const val NODE_ALERTS = "node_alerts"
    }
}
