package io.weave.client.core.control

import android.Manifest
import android.app.AppOpsManager
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Process
import android.os.SystemClock
import android.util.Log
import kotlin.math.abs

/** Which apps have a screen showing, replayed from Android's log of screens opening and closing. */
internal class ScreenLog(private val reportsStop: Boolean) {
    /** Package to its screens; true while resumed, false while paused but possibly still visible. */
    private val screens = HashMap<String, HashMap<String, Boolean>>()

    fun clear() = screens.clear()
    fun visible(): Set<String> = screens.filterValues { it.isNotEmpty() }.keys.toSet()

    /** Reading the same stretch of the log twice ends in the same state. */
    fun add(type: Int, packageName: String?, screen: String?) {
        // Nothing is on screen across a restart of the phone.
        if (type == SHUTDOWN || type == STARTUP) return clear()
        if (packageName == null) return
        val name = screen.orEmpty()
        when (type) {
            RESUMED -> screens.getOrPut(packageName, ::HashMap)[name] = true
            // Split screen and picture-in-picture pause an app that is still visible.
            PAUSED -> if (reportsStop) screens.getOrPut(packageName, ::HashMap)[name] = false else close(packageName, name)
            // A screen pauses before it stops, so this belongs to an older copy of a resumed one.
            STOPPED -> if (screens[packageName]?.get(name) == false) close(packageName, name)
        }
    }

    private fun close(packageName: String, name: String) {
        screens[packageName]?.let { it.remove(name); if (it.isEmpty()) screens.remove(packageName) }
    }

    companion object {
        const val RESUMED = 1
        const val PAUSED = 2
        const val STOPPED = 23
        const val SHUTDOWN = 26
        const val STARTUP = 27
    }
}

/** Needs the usage access that only the user can grant. The log is read, never stored. */
internal class ForegroundApps(private val context: Context) {
    private val manager = context.getSystemService(UsageStatsManager::class.java)
    private val log = ScreenLog(reportsStop = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q)
    private var readTo = 0L
    private var clock = 0L

    /** Null when Android does not say, which must never be taken for "on screen". */
    fun visible(): Set<String>? {
        if (!granted(context)) return forget()
        return try {
            val now = System.currentTimeMillis()
            val offset = now - SystemClock.elapsedRealtime()
            // Android moves its log when the clock is changed, so start over then.
            if (readTo == 0L || abs(offset - clock) > CLOCK_JUMP_MS) {
                log.clear()
                readTo = now - FIRST_READ_MS
            }
            clock = offset
            // Events can be written a little late, hence the overlap.
            val events = manager?.queryEvents(readTo - OVERLAP_MS, now + OVERLAP_MS) ?: return forget()
            val event = UsageEvents.Event()
            while (events.getNextEvent(event)) log.add(event.eventType, event.packageName, event.className)
            readTo = now
            log.visible()
        } catch (error: Exception) {
            Log.w("WeaveAppControl", "Screen log unreadable: ${error.javaClass.simpleName}")
            forget()
        }
    }

    private fun forget(): Set<String>? {
        log.clear()
        readTo = 0
        return null
    }

    companion object {
        private const val FIRST_READ_MS = 24 * 60 * 60_000L
        private const val OVERLAP_MS = 10_000L
        private const val CLOCK_JUMP_MS = 2_000L

        @Suppress("DEPRECATION")
        fun granted(context: Context): Boolean {
            val ops = context.getSystemService(AppOpsManager::class.java) ?: return false
            return when (ops.checkOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), context.packageName)) {
                AppOpsManager.MODE_ALLOWED -> true
                AppOpsManager.MODE_DEFAULT ->
                    context.checkSelfPermission(Manifest.permission.PACKAGE_USAGE_STATS) == PackageManager.PERMISSION_GRANTED
                else -> false
            }
        }
    }
}
