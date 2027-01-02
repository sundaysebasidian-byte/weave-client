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
import io.weave.client.data.RecoveryVault
import java.io.File
import java.io.IOException
import kotlinx.coroutines.delay
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

internal enum class ResumeTrigger { BOOT, UPDATE, RECREATE }

internal enum class Interruption {
    MEMORY, CRASH, SYSTEM_STOP, REVOKED, NETWORK, UNKNOWN
}

internal enum class RecoveryMethod { NETWORK, AUTOMATIC, MANUAL }

internal data class GuardEvent(
    val reason: Interruption, val time: Long, val duration: Long? = null, val method: RecoveryMethod? = null,
    val pending: Boolean = false, val elapsed: Long? = null,
)

internal data class GuardSession(
    val pid: Int = 0,
    val started: Long = 0L,
    val boot: Int = -1,
    val last: GuardEvent? = null,
    /** When Weave closed its tunnel to be replaced by a new version. */
    val updating: Long = 0L,
    /** Newest first, [last] included. */
    val history: List<GuardEvent> = listOfNotNull(last),
    val updatePause: UpdatePauseTicket? = null,
) {
    /** The same interruption may be read again later; a run of network losses counts as one. */
    fun noted(event: GuardEvent?): GuardSession {
        if (event == null || event === last || event.time > 0L && event in history) return this
        val previous = history.firstOrNull()
        val repeated = previous?.method == null && event.reason == Interruption.NETWORK && previous?.reason == Interruption.NETWORK &&
            event.time - previous.time in 0..60_000L
        return copy(last = event, history = (listOf(event) + if (repeated) history.drop(1) else history).take(MAX_EVENTS))
    }

    fun recovered(method: RecoveryMethod, now: Long, elapsed: Long, currentBoot: Int): GuardSession {
        val event = history.firstOrNull()?.takeIf { it.pending } ?: return this
        if (method == RecoveryMethod.NETWORK && event.reason != Interruption.NETWORK) return this
        val duration = when {
            !sameBoot(currentBoot) -> null
            event.elapsed != null -> elapsed - event.elapsed
            event.time > 0 -> now - event.time
            else -> null
        }?.takeIf { it >= 0 }
        val finished = event.copy(duration = duration, method = method, pending = false, elapsed = null)
        return copy(last = finished, history = listOf(finished) + history.drop(1))
    }

    fun pausedForUpdate(currentBoot: Int, now: Long) = updating > 0L && sameBoot(currentBoot) && now - updating in 0..600_000L

    fun updateOwner() = UpdatePauseOwner(pid, started, boot)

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

    companion object { const val MAX_EVENTS = 10 }
}

private val LOSSES = setOf(
    ApplicationExitInfo.REASON_SIGNALED, ApplicationExitInfo.REASON_LOW_MEMORY,
    ApplicationExitInfo.REASON_CRASH, ApplicationExitInfo.REASON_CRASH_NATIVE,
    ApplicationExitInfo.REASON_ANR, ApplicationExitInfo.REASON_INITIALIZATION_FAILURE,
)
private val FAULTS = LOSSES - ApplicationExitInfo.REASON_SIGNALED - ApplicationExitInfo.REASON_LOW_MEMORY

/**
 * The system waits up to half an hour before it restarts a service that crashed several times, so a
 * few restarts come from here. A process that keeps crashing is left to the system's longer pauses.
 * [recent] holds the reason and age of the latest exits, this one included.
 */
internal fun restartsAfterLoss(reason: Int, recent: List<Pair<Int, Long>>): Boolean =
    reason in LOSSES && (reason !in FAULTS || recent.count { (r, age) -> r in FAULTS && age in 0L..600_000L } <= 4)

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
        return GuardEvent(reason, exit.timestamp, pending = true)
    }

    private fun lost(session: GuardSession) = session.pid > 0 &&
        app.getSystemService(ActivityManager::class.java)?.runningAppProcesses?.any {
            it.pid == session.pid && it.processName == app.packageName + ":vpn"
        } == false

    /** Newest first, with an interruption that has not been written down yet. */
    fun interruptions(): List<GuardEvent> {
        val session = ProfileStorage.access(app) { read() }
        return session.noted(session.interrupted(exitFor(session), bootCount(), replacing = lost(session))).history
    }

    /** For a session whose process vanished without anyone left to notice. */
    suspend fun resumeIfLost() {
        val session = ProfileStorage.access(app) { read() }
        if (!session.sameBoot(bootCount()) || !lost(session) || RecoveryVault(app).snapshot().safeMode) return
        BootVpnReconnectReceiver.tryResume(app, ResumeTrigger.RECREATE)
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
        val now = System.currentTimeMillis()
        val history = app.getSystemService(ActivityManager::class.java)
            ?.getHistoricalProcessExitReasons(null, 0, 32).orEmpty()
            .filter { it.processName == app.packageName + ":vpn" }
        if (!restartsAfterLoss(exit.reason, history.map { it.reason to now - it.timestamp })) return
        // The dead tunnel can outlive its process for a moment, and the system may be faster than us.
        for (wait in listOf(0L, 1_500L, 4_000L)) {
            delay(wait)
            if (ProfileStorage.access(app) { read() }.pid != pid) return
            if (BootVpnReconnectReceiver.tryResume(app, ResumeTrigger.RECREATE)) return
        }
    }

    fun permitsResume(trigger: ResumeTrigger): Boolean {
        val session = ProfileStorage.access(app) { read() }
        // Before Android 14 the OS could report an update and an explicit stop identically.
        // Build 153 has only the resumable bit. Require evidence for the VPN process itself.
        val boot = bootCount()
        val time = System.currentTimeMillis()
        val ticket = session.updatePause
        if (ticket != null && ticket.owner.validAt(boot)) {
            // An old confirmation can remain visible well beyond the success TTL. A sticky
            // restart must never treat that deliberate pause as an unexpected process loss.
            return trigger == ResumeTrigger.UPDATE && ticket.matches(ticket.sessionId, boot, time) &&
                ticket.phase == UpdatePausePhase.PAUSED && session.pausedForUpdate(boot, time)
        }
        if (trigger == ResumeTrigger.UPDATE) {
            if (session.pausedForUpdate(bootCount(), System.currentTimeMillis())) return true
            if (Build.VERSION.SDK_INT < 34) return false
            val previous = previousExit(session) ?: return false
            val replaced = previous.reason == ApplicationExitInfo.REASON_PACKAGE_UPDATED &&
                previous.importance <= ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND_SERVICE &&
                System.currentTimeMillis() - previous.timestamp in 0..120_000L
            return session.permitsResume(trigger, bootCount(), null, replaced)
        }
        return session.permitsResume(trigger, bootCount(), exitFor(session), false)
    }

    fun connected(current: () -> Boolean, updated: Boolean, automatic: Boolean = false) {
        val previous = ProfileStorage.access(app) { read() }
        val boot = bootCount()
        val recent = previous.interrupted(exitFor(previous), boot, replacing = !updated && previous.pid != Process.myPid())
            .takeIf { it !== previous.last }
        update { old ->
            if (!current()) return@update old
            val now = System.currentTimeMillis()
            val method = if (automatic) RecoveryMethod.AUTOMATIC else RecoveryMethod.MANUAL
            val interruption = recent?.copy(pending = true)
            old.noted(interruption).recovered(method, now, android.os.SystemClock.elapsedRealtime(), boot)
                .copy(pid = Process.myPid(), started = now, boot = boot, updating = 0L, updatePause = null)
        }
        if (current()) ConnectionWatchJob.watch(app, wanted = true)
    }

    fun disconnected(revoked: Boolean) {
        ConnectionWatchJob.watch(app, wanted = false)
        update {
            val event = if (revoked) GuardEvent(Interruption.REVOKED, System.currentTimeMillis(),
                pending = true, elapsed = android.os.SystemClock.elapsedRealtime()) else null
            it.noted(event).ended()
        }
    }

    /** Do not let installer failure callbacks consume any other installer session. */
    fun reserveUpdatePause(id: Int): Boolean {
        var accepted = false
        val saved = update { state ->
            val boot = bootCount()
            val now = System.currentTimeMillis()
            val existing = state.updatePause
            val reusable = existing?.takeIf { it.matches(it.sessionId, boot, now) }
            val ticket = if (reusable != null) reusable else {
                if (state.pid <= 0 || lost(state)) return@update state
                UpdatePauseProtocol.reserve(null, id, state.updateOwner(), boot, now)
            }
            accepted = ticket?.matches(id, boot, now) == true && ticket.phase in setOf(
                UpdatePausePhase.REQUESTED, UpdatePausePhase.STOPPING, UpdatePausePhase.PAUSED,
            )
            if (accepted) state.copy(updatePause = ticket) else state
        }
        return saved && accepted
    }

    fun isUpdatePauseIdle(): Boolean = ProfileStorage.access(app) {
        val ticket = read().updatePause
        ticket == null || !ticket.matches(ticket.sessionId, bootCount(), System.currentTimeMillis())
    }

    fun updatePausePhase(id: Int): UpdatePausePhase? = ProfileStorage.access(app) {
        val now = System.currentTimeMillis()
        read().updatePause?.takeIf { it.matches(id, bootCount(), now) }?.phase
    }

    fun claimUpdatePause(id: Int): UpdatePauseTicket? {
        var claimed: UpdatePauseTicket? = null
        val saved = update { old ->
            if (old.pid != Process.myPid()) return@update old
            val result = UpdatePauseProtocol.claim(
                old.updatePause, id, old.updateOwner(), bootCount(), System.currentTimeMillis(),
            )
            if (result.effect != UpdatePauseEffect.STOP) return@update old
            claimed = result.ticket
            old.copy(updatePause = result.ticket)
        }
        return claimed.takeIf { saved }
    }

    /** An unaccepted command never closed a tunnel and can never issue a resume. */
    fun rejectUpdateStop(ticket: UpdatePauseTicket) {
        update {
            val current = it.updatePause
            if (current?.sessionId == ticket.sessionId && current.owner == ticket.owner &&
                current.phase in setOf(UpdatePausePhase.STOPPING, UpdatePausePhase.CANCELLED_STOPPING)
            ) it.copy(updatePause = null) else it
        }
    }

    /** Called after both the old engine and its held Android TUN descriptor have closed. */
    fun finishUpdatePause(ticket: UpdatePauseTicket, current: () -> Boolean): UpdatePauseEffect {
        var effect = UpdatePauseEffect.NONE
        val saved = update { old ->
            if (!current()) return@update old
            val now = System.currentTimeMillis()
            val result = UpdatePauseProtocol.closed(old.updatePause, ticket.sessionId, ticket.owner, bootCount(), now)
            effect = result.effect
            if (effect == UpdatePauseEffect.NONE) return@update old
            old.ended().copy(updatePause = result.ticket,
                updating = if (effect == UpdatePauseEffect.ACK_PAUSED) now else 0L)
        }
        if (!saved || !current()) return UpdatePauseEffect.NONE
        if (effect != UpdatePauseEffect.NONE) ConnectionWatchJob.watch(app, wanted = false)
        return effect
    }

    fun cancelUpdatePause(id: Int): Boolean {
        var resume = false
        val saved = update { old ->
            val result = UpdatePauseProtocol.cancel(old.updatePause, id, bootCount(), System.currentTimeMillis())
            resume = result.effect == UpdatePauseEffect.RESUME
            old.copy(updatePause = result.ticket, updating = if (resume) 0L else old.updating)
        }
        return saved && resume
    }

    fun canRecoverUpdatePause(id: Int): Boolean = ProfileStorage.access(app) {
        val ticket = read().updatePause
        // An app-issued cancellation never authorizes an unrelated/recreated VPN owner.
        ticket?.owner?.pid == Process.myPid() &&
            UpdatePauseProtocol.canRecover(ticket, id, bootCount(), System.currentTimeMillis())
    }

    /** A fresh owner wins, and leaves no old install callback entitled to reopen the tunnel. */
    fun retireUpdatePause() {
        update { if (it.updatePause != null) it.copy(updatePause = null, updating = 0L) else it }
    }

    private fun GuardSession.ended() = copy(pid = 0, started = 0L, boot = bootCount(), updating = 0L, updatePause = null)

    fun restored(method: RecoveryMethod, current: () -> Boolean) = update {
        if (it.pid == Process.myPid() && current()) {
            it.recovered(method, System.currentTimeMillis(), android.os.SystemClock.elapsedRealtime(), bootCount())
        } else it
    }

    fun offline(time: Long, elapsed: Long, current: () -> Boolean) = update {
        if (it.pid == Process.myPid() && current()) {
            it.noted(GuardEvent(Interruption.NETWORK, time, pending = true, elapsed = elapsed))
        } else it
    }

    private fun read(): GuardSession {
        if (!file.baseFile.exists() && !File(file.baseFile.path + ".bak").exists()) return GuardSession()
        return try {
            val json = JSONObject(file.readFully().decodeToString())
            fun event(from: JSONObject) = Interruption.entries.find { it.name == from.optString("reason") }
                ?.let { reason ->
                    GuardEvent(reason, from.optLong("time"), from.optLong("duration", -1).takeIf { it >= 0 },
                        RecoveryMethod.entries.find { it.name == from.optString("method") },
                        from.optBoolean("pending"), from.optLong("elapsed", -1).takeIf { it >= 0 })
                }
            val last = event(json)
            // Versions before 0.8.11 kept the latest one only.
            val history = json.optJSONArray("history")?.let { saved ->
                (0 until minOf(saved.length(), GuardSession.MAX_EVENTS)).mapNotNull { event(saved.getJSONObject(it)) }
            } ?: listOfNotNull(last)
            val ticket = json.optJSONObject("updatePause")?.let { saved ->
                val owner = UpdatePauseOwner(saved.optInt("pid", -1), saved.optLong("started", -1),
                    saved.optInt("boot", -1))
                val id = saved.optInt("sessionId", -1)
                val changed = saved.optLong("changedAt", -1)
                val phase = UpdatePausePhase.entries.find { it.name == saved.optString("phase") }
                if (phase != null && id >= 0 && changed > 0 && owner.validAt(owner.boot)) {
                    UpdatePauseTicket(id, owner, phase, changed)
                } else null
            }
            GuardSession(json.getInt("pid"), json.getLong("started"), json.getInt("boot"), last,
                json.optLong("updating"), history, ticket)
        } catch (_: JSONException) {
            Log.w(TAG, "Invalid connection history")
            GuardSession()
        } catch (_: IOException) {
            Log.w(TAG, "Connection history unavailable")
            GuardSession()
        }
    }

    private fun update(change: (GuardSession) -> GuardSession): Boolean =
        try {
            ProfileStorage.access(app) {
                val old = read()
                val next = change(old)
                if (old == next) return@access true
                val json = JSONObject().put("pid", next.pid).put("started", next.started).put("boot", next.boot)
                if (next.updating > 0L) json.put("updating", next.updating)
                next.updatePause?.let { ticket ->
                    json.put("updatePause", JSONObject().put("sessionId", ticket.sessionId)
                        .put("pid", ticket.owner.pid).put("started", ticket.owner.started)
                        .put("boot", ticket.owner.boot).put("phase", ticket.phase.name)
                        .put("changedAt", ticket.changedAt))
                }
                fun JSONObject.event(event: GuardEvent) = put("reason", event.reason.name).put("time", event.time)
                    .put("duration", event.duration).put("method", event.method?.name)
                    .put("pending", event.pending).put("elapsed", event.elapsed)
                next.last?.let { json.event(it) }
                json.put("history", JSONArray(next.history.map { JSONObject().event(it) }))
                val stream = file.startWrite()
                try {
                    stream.write(json.toString().encodeToByteArray())
                    file.finishWrite(stream)
                } catch (error: IOException) {
                    file.failWrite(stream)
                    throw error
                }
                if (old.updatePause == next.updatePause) true else {
                    // Android AtomicFile.finishWrite can log a failed sync/rename without
                    // throwing. Do not emit STOP, ACK or RESUME without matching readback.
                    val saved = read()
                    saved.updatePause == next.updatePause && saved.pid == next.pid &&
                        saved.started == next.started && saved.boot == next.boot && saved.updating == next.updating
                }
            }
        } catch (_: IOException) {
            Log.w(TAG, "Cannot save connection history")
            false
        }

    private companion object { const val TAG = "ConnectionGuard" }
}
