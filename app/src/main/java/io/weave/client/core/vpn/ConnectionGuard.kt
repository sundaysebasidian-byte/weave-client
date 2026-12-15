package io.weave.client.core.vpn

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Build
import android.os.Process
import android.provider.Settings
import android.util.AtomicFile
import android.util.Log
import io.weave.client.data.ProfileStorage
import java.io.File
import java.io.IOException
import org.json.JSONException
import org.json.JSONObject

internal enum class ResumeTrigger { BOOT, UPDATE, RECREATE }

internal enum class Interruption {
    MEMORY, CRASH, SYSTEM_STOP, REVOKED, NETWORK, UNKNOWN
}

internal data class GuardEvent(val reason: Interruption, val time: Long)

internal data class GuardSession(
    val pid: Int = 0,
    val started: Long = 0L,
    val boot: Int = -1,
    val last: GuardEvent? = null,
) {
    fun sameBoot(current: Int) = boot >= 0 && boot == current

    fun recentLoss(expectedPid: Int, currentBoot: Int, exitTime: Long, now: Long): Boolean =
        pid > 0 && pid == expectedPid && sameBoot(currentBoot) && exitTime >= started &&
            now - exitTime in 0L..30_000L

    fun interrupted(exit: GuardEvent?, currentBoot: Int, replacing: Boolean): GuardEvent? {
        if (pid == 0) return last
        if (exit != null && exit.time >= started) return exit
        // A reboot is expected. On older systems we may only know that the session vanished.
        if (replacing && sameBoot(currentBoot)) return GuardEvent(Interruption.UNKNOWN, 0)
        return last
    }

    fun permitsResume(trigger: ResumeTrigger, currentBoot: Int, exit: GuardEvent?, updated: Boolean): Boolean {
        if (exit != null && exit.time >= started && exit.reason == Interruption.SYSTEM_STOP) return false
        return when (trigger) {
            ResumeTrigger.BOOT -> !sameBoot(currentBoot)
            ResumeTrigger.UPDATE -> updated && (boot < 0 || sameBoot(currentBoot))
            ResumeTrigger.RECREATE -> boot < 0 || currentBoot < 0 || sameBoot(currentBoot)
        }
    }
}

/** One device-local marker. The existing profile remains the only source for routes and secrets. */
internal class ConnectionGuard(context: Context) {
    private val app = context.applicationContext
    private val file = AtomicFile(File(app.noBackupFilesDir, "connection-guard.json"))

    private fun bootCount() = try {
        Settings.Global.getInt(app.contentResolver, Settings.Global.BOOT_COUNT, -1)
    } catch (_: SecurityException) {
        -1
    }

    @androidx.annotation.RequiresApi(30)
    private fun previousExit(session: GuardSession): ApplicationExitInfo? {
        val manager = app.getSystemService(ActivityManager::class.java) ?: return null
        return try {
            manager.getHistoricalProcessExitReasons(null, session.pid, 16)
                .filter { (session.pid == 0 || it.pid == session.pid) &&
                    it.processName == app.packageName + ":vpn" && it.timestamp >= session.started }
                .let { records ->
                    if (session.pid == 0) records.maxByOrNull { it.timestamp }
                    else records.minByOrNull { it.timestamp }
                }
        } catch (_: SecurityException) {
            null
        }
    }

    private fun exitFor(session: GuardSession): GuardEvent? {
        if (Build.VERSION.SDK_INT < 30 || session.pid <= 0) return null
        val exit = previousExit(session) ?: return null
        if (Build.VERSION.SDK_INT >= 34 && exit.reason == ApplicationExitInfo.REASON_PACKAGE_UPDATED) return null
        val reason = when (exit.reason) {
            ApplicationExitInfo.REASON_LOW_MEMORY -> Interruption.MEMORY
            ApplicationExitInfo.REASON_CRASH, ApplicationExitInfo.REASON_CRASH_NATIVE,
            ApplicationExitInfo.REASON_ANR -> Interruption.CRASH
            ApplicationExitInfo.REASON_USER_REQUESTED, ApplicationExitInfo.REASON_USER_STOPPED -> Interruption.SYSTEM_STOP
            else -> Interruption.UNKNOWN
        }
        return GuardEvent(reason, exit.timestamp)
    }

    fun latest(): GuardEvent? {
        val session = ProfileStorage.access(app) { read() }
        val manager = app.getSystemService(ActivityManager::class.java)
        val missing = session.pid > 0 && manager?.runningAppProcesses?.any {
            it.pid == session.pid && it.processName == app.packageName + ":vpn"
        } == false
        return session.interrupted(exitFor(session), bootCount(), replacing = missing)
    }

    // Some systems unbind the VPN before scheduling a sticky restart. Only act on
    // a confirmed recent foreground process loss, never after a stop or a crash loop.
    @androidx.annotation.RequiresApi(30)
    suspend fun retryLostProcess(pid: Int) {
        val session = ProfileStorage.access(app) { read() }
        if (session.pid != pid) return
        val exit = previousExit(session) ?: return
        if (!session.recentLoss(pid, bootCount(), exit.timestamp, System.currentTimeMillis())) return
        if (exit.importance > ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND_SERVICE) return
        val killed = exit.reason == ApplicationExitInfo.REASON_SIGNALED && exit.status == android.system.OsConstants.SIGKILL
        if (!killed && exit.reason != ApplicationExitInfo.REASON_LOW_MEMORY) return
        BootVpnReconnectReceiver.tryResume(app, ResumeTrigger.RECREATE)
    }

    fun permitsResume(trigger: ResumeTrigger): Boolean {
        val session = ProfileStorage.access(app) { read() }
        // Before Android 14 the OS could report an update and an explicit stop identically.
        // Build 153 has only the resumable bit. Require evidence for the VPN process itself.
        if (trigger == ResumeTrigger.UPDATE) {
            if (Build.VERSION.SDK_INT < 34) return false
            val previous = previousExit(session) ?: return false
            val replaced = previous.reason == ApplicationExitInfo.REASON_PACKAGE_UPDATED &&
                previous.importance <= ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND_SERVICE &&
                System.currentTimeMillis() - previous.timestamp in 0..120_000L
            return session.permitsResume(trigger, bootCount(), null, replaced)
        }
        return session.permitsResume(trigger, bootCount(), exitFor(session), false)
    }

    fun connected(current: () -> Boolean, updated: Boolean) {
        val previous = ProfileStorage.access(app) { read() }
        val boot = bootCount()
        val recent = previous.interrupted(exitFor(previous), boot, replacing = !updated && previous.pid != Process.myPid())
        update { old ->
            if (current()) GuardSession(Process.myPid(), System.currentTimeMillis(), boot, recent) else old
        }
    }

    fun disconnected(revoked: Boolean) = update {
        val last = if (revoked) GuardEvent(Interruption.REVOKED, System.currentTimeMillis()) else it.last
        GuardSession(boot = bootCount(), last = last)
    }

    fun offline(current: () -> Boolean) = update {
        if (it.pid == Process.myPid() && current()) {
            it.copy(last = GuardEvent(Interruption.NETWORK, System.currentTimeMillis()))
        } else it
    }

    private fun read(): GuardSession {
        if (!file.baseFile.exists() && !File(file.baseFile.path + ".bak").exists()) return GuardSession()
        return try {
            val json = JSONObject(file.readFully().decodeToString())
            val reason = Interruption.entries.find { it.name == json.optString("reason") }
            GuardSession(json.getInt("pid"), json.getLong("started"), json.getInt("boot"),
                reason?.let { GuardEvent(it, json.optLong("time")) })
        } catch (_: JSONException) {
            Log.w(TAG, "Invalid connection history")
            GuardSession()
        } catch (_: IOException) {
            Log.w(TAG, "Connection history unavailable")
            GuardSession()
        }
    }

    private fun update(change: (GuardSession) -> GuardSession) {
        try {
            ProfileStorage.access(app) {
                val old = read()
                val next = change(old)
                if (old == next) return@access
                val json = JSONObject().put("pid", next.pid).put("started", next.started).put("boot", next.boot)
                next.last?.let { json.put("reason", it.reason.name).put("time", it.time) }
                val stream = file.startWrite()
                try {
                    stream.write(json.toString().encodeToByteArray())
                    file.finishWrite(stream)
                } catch (error: IOException) {
                    file.failWrite(stream)
                    throw error
                }
            }
        } catch (_: IOException) {
            Log.w(TAG, "Cannot save connection history")
        }
    }

    private companion object { const val TAG = "ConnectionGuard" }
}
