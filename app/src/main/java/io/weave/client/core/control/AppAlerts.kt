package io.weave.client.core.control

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import io.weave.client.MainActivity
import io.weave.client.R
import io.weave.client.domain.NodeDisplayName
import io.weave.client.domain.TrafficFormat
import java.util.Date

/** Reminders about app limits and nodes, on a channel of their own so they can be turned off. */
internal class AppAlerts(private val context: Context) {
    private val manager = context.getSystemService(NotificationManager::class.java)

    fun limit(alert: LimitAlert) {
        val label = label(alert.packageName)
        val used = TrafficFormat.bytes(alert.used)
        val limit = TrafficFormat.bytes(alert.limit)
        post(
            "limit:${alert.packageName}",
            context.getString(if (alert.percent >= 100) R.string.ctl_alert_reached else R.string.ctl_alert_near, label),
            context.getString(if (alert.stopped) R.string.ctl_alert_stopped else R.string.ctl_alert_used, used, limit),
        )
    }

    fun node(failure: NodeFailure): Boolean {
        val name = NodeDisplayName.core(failure.name.replaceFirst(NODE_PREFIX, ""))
        val detail = context.getString(R.string.ctl_alert_node_detail, failure.failed.toString(), failure.hosts.toString())
        val answered = failure.answeredAt.takeIf { it > 0 }?.let {
            " " + context.getString(R.string.ctl_alert_node_last, android.text.format.DateFormat.getTimeFormat(context).format(Date(it)))
        }.orEmpty()
        return post("node:${failure.name}", context.getString(R.string.ctl_alert_node, name), detail + answered, MainActivity.ACTION_CHOOSE_EXIT)
    }

    fun nodeRecovered(name: String) = manager.cancel("node:$name", ID)

    fun notEnforced() { post("controls", context.getString(R.string.ctl_title), context.getString(R.string.ctl_not_enforced)) }

    fun enforced() = manager.cancel("controls", ID)

    /** Background limits cannot be judged any more; the named apps stay blocked until the user acts. */
    fun accessLost(packages: List<String>) {
        post("access", context.getString(R.string.ctl_title),
            context.getString(R.string.ctl_access_lost, packages.joinToString { label(it) }))
    }

    fun accessBack() = manager.cancel("access", ID)

    private fun label(packageName: String): String = runCatching {
        context.packageManager.getApplicationLabel(context.packageManager.getApplicationInfo(packageName, 0)).toString()
            .lineSequence().first().take(60)
    }.getOrDefault(packageName)

    private fun post(tag: String, title: String, body: String, action: String? = null): Boolean =
        postAppControlAlert(
            notificationsEnabled = { manager.areNotificationsEnabled() },
            ensureChannel = {
                manager.createNotificationChannel(
                    NotificationChannel(CHANNEL, context.getString(R.string.ctl_channel), NotificationManager.IMPORTANCE_DEFAULT),
                )
            },
            channelImportance = { manager.getNotificationChannel(CHANNEL)?.importance },
            notify = {
                val open = PendingIntent.getActivity(
                    context, if (action == null) REQUEST_OPEN else REQUEST_EXIT,
                    Intent(context, MainActivity::class.java).setAction(action)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
                )
                manager.notify(tag, ID, NotificationCompat.Builder(context, CHANNEL)
                    .setSmallIcon(R.drawable.ic_stat_weave)
                    .setContentTitle(title)
                    .setContentText(body)
                    .setStyle(NotificationCompat.BigTextStyle().bigText(body))
                    .setOnlyAlertOnce(true)
                    .setAutoCancel(true)
                    .setContentIntent(open)
                    .build())
            },
        )

    companion object {
        const val CHANNEL = "usage_and_nodes"
        private const val ID = 1109
        private const val REQUEST_OPEN = 1110
        private const val REQUEST_EXIT = 1111
        private val NODE_PREFIX = Regex("^weave:[^:]{1,8}:")
    }
}

/** Report manager acceptance, not a claim that a notification appeared on screen. */
internal fun postAppControlAlert(
    notificationsEnabled: () -> Boolean,
    ensureChannel: () -> Unit,
    channelImportance: () -> Int?,
    notify: () -> Unit,
): Boolean {
    return try {
        if (!notificationsEnabled()) return false
        ensureChannel()
        val importance = channelImportance() ?: return false
        if (importance == NotificationManager.IMPORTANCE_NONE) return false
        notify()
        true
    } catch (_: SecurityException) {
        // Permission can be revoked between any of the checks and the call.
        false
    }
}
