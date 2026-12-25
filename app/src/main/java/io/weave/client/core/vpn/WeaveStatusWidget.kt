package io.weave.client.core.vpn

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.BroadcastReceiver
import android.content.IntentFilter
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.view.View
import android.os.Bundle
import android.os.PowerManager
import io.weave.client.domain.TrafficFormat
import android.widget.RemoteViews
import androidx.core.content.ContextCompat
import io.weave.client.MainActivity
import io.weave.client.R
import io.weave.client.WeaveLocales
import io.weave.client.domain.RoutingMode
import io.weave.client.domain.WeaveLanguage
import io.weave.client.data.RuntimeSettingsStore
import io.weave.client.domain.ConnectionState
import io.weave.client.ui.localizeWeaveText
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean

/**
 * The resizable home screen widget: the connection state as a headline, the routing mode and exit
 * while connected, and a shortcut that either controls Weave or opens Android VPN settings.
 * It lives in `:vpn` and redraws when runtime state, exit, or session ownership changes.
 */
class WeaveStatusWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, appWidgetIds: IntArray) {
        observe(context)
        render(context, manager, appWidgetIds)
        signalInstanceChange(context)
    }

    override fun onAppWidgetOptionsChanged(context: Context, manager: AppWidgetManager, id: Int, options: Bundle) {
        render(context, manager, intArrayOf(id))
    }

    override fun onDisabled(context: Context) {
        stopWaitingForScreen(context.applicationContext)
        signalInstanceChange(context)
    }

    private fun signalInstanceChange(context: Context) {
        context.sendBroadcast(Intent(ACTION_INSTANCES_CHANGED).setPackage(context.packageName))
    }

    companion object {
        internal const val ACTION_INSTANCES_CHANGED = "io.weave.client.widget.INSTANCES_CHANGED"
        internal fun hasInstances(context: Context): Boolean =
            AppWidgetManager.getInstance(context)
                .getAppWidgetIds(ComponentName(context, WeaveStatusWidget::class.java)).isNotEmpty()

        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        private val observing = AtomicBoolean(false)
        private const val REQUEST_OPEN_WIDGET = 1123
        private const val REQUEST_CONNECT = 21
        private const val REQUEST_DISCONNECT = 22
        private const val REQUEST_SYSTEM_SETTINGS = 23

        private val display = kotlinx.coroutines.flow.MutableStateFlow(true)

        internal fun interactive(value: Boolean) {
            display.value = value
        }

        /** Starts one process-wide observer; later calls are no-ops. */
        fun observe(context: Context) {
            if (!observing.compareAndSet(false, true)) return
            val app = context.applicationContext
            scope.launch {
                combine(VpnRuntimeState.snapshot, VpnRuntimeState.exitName, SystemVpnProtection.policyChanges, display, VpnRuntimeState.rates) {
                    snapshot, exit, _, interactive, rates ->
                    // Never defer a terminal state: this process may be gone before the screen wakes.
                    if (!interactive && snapshot.state == ConnectionState.CONNECTED) null
                    else Triple(snapshot.state to snapshot.trustedPause, exit to rates, SystemVpnProtection.hasSystemManagedSession())
                }.distinctUntilChanged().collect { if (it != null) refresh(app) }
            }
        }

        fun refresh(context: Context) {
            val manager = AppWidgetManager.getInstance(context)
            val ids = manager.getAppWidgetIds(ComponentName(context, WeaveStatusWidget::class.java))
            if (ids.isNotEmpty()) render(context, manager, ids)
        }

        private var waiting = false
        private val screenOn = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                val app = context.applicationContext
                stopWaitingForScreen(app)
                val pending = goAsync()
                scope.launch {
                    try { refresh(app) } finally { pending.finish() }
                }
            }
        }

        @Synchronized private fun stopWaitingForScreen(app: Context) {
            if (waiting) {
                app.unregisterReceiver(screenOn)
                waiting = false
            }
        }

        @Synchronized private fun deferWhileAsleep(app: Context): Boolean {
            val power = app.getSystemService(PowerManager::class.java)
            if (power.isInteractive || VpnRuntimeState.snapshot.value.state != ConnectionState.CONNECTED) return false
            if (!waiting) {
                ContextCompat.registerReceiver(app, screenOn, IntentFilter(Intent.ACTION_SCREEN_ON),
                    ContextCompat.RECEIVER_NOT_EXPORTED)
                waiting = true
            }
            if (!power.isInteractive) return true
            stopWaitingForScreen(app)
            return false
        }

        private fun render(context: Context, manager: AppWidgetManager, ids: IntArray) {
            if (deferWhileAsleep(context.applicationContext)) return
            val localized = WeaveLocales.wrap(context)
            ids.groupBy {
                val width = manager.getAppWidgetOptions(it).getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH)
                (width >= 220) to (width < 152)
            }.forEach { (sizes, group) ->
                manager.updateAppWidget(group.toIntArray(), views(localized, wide = sizes.first, narrow = sizes.second))
            }
        }

        /** The widget's views for the current runtime state; also rendered by the UI tests. */
        internal fun views(context: Context, wide: Boolean = false, narrow: Boolean = false): RemoteViews {
            val snapshot = VpnRuntimeState.snapshot.value
            val state = snapshot.state
            val exit = VpnRuntimeState.exitName.value
            val language = WeaveLanguage.matchSystem(context.resources.configuration.locales[0])
            val connected = state == ConnectionState.CONNECTED
            val action = VpnShortcutAction.forSession(snapshot, SystemVpnProtection.hasSystemManagedSession())
            val views = RemoteViews(context.packageName, R.layout.widget_status)
            val status = when {
                snapshot.trustedPause -> context.getString(R.string.auto_paused)
                connected -> language?.let { localizeWeaveText("已连接", it) } ?: context.getString(R.string.sp_online)
                state == ConnectionState.CONNECTING -> language?.let { localizeWeaveText("正在连接", it) }
                    ?: context.getString(R.string.tile_connecting)
                else -> language?.let { localizeWeaveText("未连接", it) } ?: context.getString(R.string.sp_offline)
            }
            val headline = when {
                snapshot.trustedPause -> context.getString(R.string.widget_paused)
                !narrow -> status
                connected -> context.getString(R.string.widget_on)
                state == ConnectionState.CONNECTING -> context.getString(R.string.widget_wait)
                else -> context.getString(R.string.widget_off)
            }
            views.setTextViewText(R.id.widget_status, headline)
            views.setContentDescription(R.id.widget_status, status)
            // The mode is read when drawn; showing it only while connected keeps a stale value
            // from sitting on the home screen after it changes in the app.
            views.setTextViewText(
                R.id.widget_mode,
                context.getString(when (if (connected && wide) RuntimeSettingsStore(context).routingMode() else null) {
                    RoutingMode.RULE -> R.string.diag_rule
                    RoutingMode.GLOBAL -> R.string.widget_global
                    RoutingMode.DIRECT -> R.string.net_direct
                    null -> R.string.tile_label
                }),
            )
            views.setInt(
                R.id.widget_dot,
                "setColorFilter",
                ContextCompat.getColor(
                    context,
                    when (state) {
                        ConnectionState.CONNECTED -> R.color.widget_dot_on
                        ConnectionState.ERROR -> R.color.widget_dot_error
                        else -> R.color.widget_dot_off
                    },
                ),
            )
            if (connected && exit != null) {
                views.setTextViewText(R.id.widget_exit, exit)
                views.setViewVisibility(R.id.widget_exit, View.VISIBLE)
            } else {
                // A launcher may reapply RemoteViews to the existing view tree.
                views.setTextViewText(R.id.widget_exit, "")
                views.setViewVisibility(R.id.widget_exit, View.GONE)
            }
            val rates = VpnRuntimeState.rates.value.takeIf { connected }
            val speed = rates?.let { (up, down) ->
                if (wide) context.getString(R.string.notification_speed, TrafficFormat.bytes(up), TrafficFormat.bytes(down))
                else "↓ ${TrafficFormat.rate(down)}"
            }.orEmpty().replace(".0 ", " ")
            views.setTextViewText(R.id.widget_speed, speed)
            views.setViewVisibility(R.id.widget_speed, if (speed.isEmpty()) View.GONE else View.VISIBLE)
            views.setViewVisibility(R.id.widget_mode, if (wide) View.VISIBLE else View.GONE)
            views.setTextViewText(R.id.widget_choose, context.getString(if (narrow) R.string.library_exit else R.string.action_choose_exit))
            views.setViewVisibility(R.id.widget_choose, if (connected && exit != null) View.GONE else View.VISIBLE)
            val choose = context.getString(R.string.action_choose_exit)
            views.setContentDescription(R.id.widget_route, listOfNotNull(choose, exit, speed).joinToString(" · "))
            views.setOnClickPendingIntent(R.id.widget_route, PendingIntent.getActivity(
                context, 1124, Intent(context, MainActivity::class.java).setAction(MainActivity.ACTION_CHOOSE_EXIT)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            ))
            views.setContentDescription(
                R.id.widget_power,
                when (action) {
                    VpnShortcutAction.SYSTEM_SETTINGS -> context.getString(R.string.widget_settings)
                    VpnShortcutAction.DISCONNECT -> context.getString(R.string.action_disconnect)
                    VpnShortcutAction.CONNECT -> context.getString(R.string.action_connect)
                },
            )
            views.setOnClickPendingIntent(R.id.widget_power, powerPendingIntent(context, action))
            views.setOnClickPendingIntent(
                R.id.widget_root,
                PendingIntent.getActivity(
                    context,
                    REQUEST_OPEN_WIDGET,
                    Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
                ),
            )
            return views
        }

        internal fun powerPendingIntent(context: Context, action: VpnShortcutAction): PendingIntent {
            val flags = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            return when (action) {
                VpnShortcutAction.SYSTEM_SETTINGS -> PendingIntent.getActivity(
                    context, REQUEST_SYSTEM_SETTINGS, systemVpnSettingsIntent(), flags,
                )
                VpnShortcutAction.DISCONNECT -> PendingIntent.getService(
                    context, REQUEST_DISCONNECT,
                    Intent(context, WeaveVpnService::class.java).setAction(WeaveVpnService.ACTION_STOP), flags,
                )
                // Connecting may need VPN consent, which only an activity can ask for.
                VpnShortcutAction.CONNECT -> PendingIntent.getActivity(
                    context, REQUEST_CONNECT,
                    Intent(context, MainActivity::class.java)
                        .setAction(MainActivity.ACTION_CONNECT)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), flags,
                )
            }
        }

    }
}
