package io.weave.client.apps

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Process
import android.os.UserHandle
import androidx.core.app.NotificationCompat
import io.weave.client.MainActivity
import io.weave.client.R
import io.weave.client.data.AppRouteStore
import java.util.UUID

internal data class AppInstall(val name: String, val installed: Long, val system: Boolean, val currentUser: Boolean)

internal fun newInstalls(rows: List<AppInstall>, since: Long, now: Long, routed: Set<String>): List<AppInstall> =
    rows.filter { it.currentUser && !it.system && it.installed > since && it.installed <= now && it.name !in routed }
        .distinctBy { it.name }

/** A blocked or not-yet-known channel cannot consume the reminder's time window. */
internal fun newAppReminderCanPost(notificationsEnabled: () -> Boolean, channelImportance: () -> Int?): Boolean =
    try {
        notificationsEnabled() && (channelImportance() ?: NotificationManager.IMPORTANCE_NONE) > NotificationManager.IMPORTANCE_NONE
    } catch (_: SecurityException) {
        false
    }

/** Manager acceptance is not a delivery receipt. Keep the prior watermark if posting became unavailable. */
internal fun completeNewAppReminderScan(
    eligible: List<AppInstall>, ready: () -> Boolean, post: (AppInstall) -> Unit, advance: () -> Unit,
) {
    if (!ready()) return
    for (row in eligible) {
        if (!ready()) return
        try { post(row) } catch (_: SecurityException) { return }
    }
    if (ready()) advance()
}

/** No manifest receiver or package inventory. A successful foreground scan advances the watermark. */
internal object NewAppReminders {
    const val ACTION = "io.weave.client.NEW_APP_EXIT"
    private const val CHANNEL = "new_app_exits"
    private fun prefs(context: Context) = context.getSharedPreferences(CHANNEL, Context.MODE_PRIVATE)
    fun enabled(context: Context) = prefs(context).contains("since")

    @Synchronized fun set(context: Context, on: Boolean) {
        val editor = prefs(context).edit().clear()
        if (on) editor.putLong("since", System.currentTimeMillis()).putString("token", UUID.randomUUID().toString())
        check(editor.commit())
        if (!on) {
            val manager = context.getSystemService(NotificationManager::class.java)
            manager.activeNotifications.filter { it.notification.channelId == CHANNEL }.forEach { manager.cancel(it.tag, it.id) }
        }
    }

    @Suppress("DEPRECATION")
    private fun install(context: Context, name: String): AppInstall? = try {
        val pkg = context.packageManager.getPackageInfo(name, 0)
        pkg.applicationInfo?.let {
            AppInstall(name, pkg.firstInstallTime,
                it.flags and (ApplicationInfo.FLAG_SYSTEM or ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) != 0,
                UserHandle.getUserHandleForUid(it.uid) == Process.myUserHandle())
        }
    } catch (_: PackageManager.NameNotFoundException) { null }

    @Synchronized fun checkOnOpen(context: Context) {
        val state = prefs(context)
        val token = state.getString("token", null) ?: return
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        if (!manager.areNotificationsEnabled()) return
        val title = context.getString(R.string.rule_new_apps)
        manager.createNotificationChannel(NotificationChannel(CHANNEL, title, NotificationManager.IMPORTANCE_DEFAULT))
        fun ready() = newAppReminderCanPost(manager::areNotificationsEnabled) {
            manager.getNotificationChannel(CHANNEL)?.importance
        }
        if (!ready()) return
        val since = state.getLong("since", 0)
        val now = System.currentTimeMillis()
        if (since <= 0 || now <= since) return
        // Only inspect visible launcher packages. Load labels just for notifications we will post.
        val apps = InstalledAppRepository(context).launcherActivities().mapNotNull { info ->
            val application = info.activityInfo?.applicationInfo ?: return@mapNotNull null
            if (application.packageName == context.packageName || application.flags and ApplicationInfo.FLAG_SYSTEM != 0 ||
                UserHandle.getUserHandleForUid(application.uid) != Process.myUserHandle()) return@mapNotNull null
            application.packageName to info
        }.toMap()
        val rows = apps.keys.mapNotNull { install(context, it) }
        val existing = if (rows.any { it.installed > since }) {
            AppRouteStore(context).snapshot().mapTo(hashSetOf()) { it.packageName }
        } else emptySet()
        val eligible = newInstalls(rows, since, now, existing)
        completeNewAppReminderScan(eligible, ::ready, post = { row ->
            val intent = Intent(context, MainActivity::class.java).setAction(ACTION)
                .putExtra("token", token).putExtra("app", row.name).putExtra("installed", row.installed)
                .setData(android.net.Uri.fromParts("package", row.name, null))
            val pending = PendingIntent.getActivity(context, 0, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
            val notification = NotificationCompat.Builder(context, CHANNEL).setSmallIcon(R.drawable.ic_stat_weave)
                .setContentTitle(apps.getValue(row.name).loadLabel(context.packageManager).toString().lineSequence().first().take(80))
                .setContentText(context.getString(R.string.action_choose_exit))
                .setVisibility(NotificationCompat.VISIBILITY_SECRET).setAutoCancel(true).setOnlyAlertOnce(true)
                .setContentIntent(pending).build()
            manager.notify(row.name, 2301, notification)
        }, advance = { check(state.edit().putLong("since", now).commit()) })
    }

    fun resolve(context: Context, intent: Intent): InstalledApp? {
        val token = prefs(context).getString("token", null) ?: return null
        if (intent.getStringExtra("token") != token) return null
        val name = intent.getStringExtra("app") ?: return null
        val row = install(context, name) ?: return null
        if (row.system || !row.currentUser || row.installed != intent.getLongExtra("installed", -1)) return null
        return InstalledAppRepository(context).launcherApps(name).singleOrNull()
    }
}
