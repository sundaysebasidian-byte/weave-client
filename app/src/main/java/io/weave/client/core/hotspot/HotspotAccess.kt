package io.weave.client.core.hotspot

import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.Binder
import android.os.IBinder
import android.os.Process
import java.io.File
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import rikka.shizuku.Shizuku

internal enum class AccessState { SHIZUKU, SHIZUKU_ASK, ROOT, NONE }

/** Starts the helper through Shizuku or root. Runs in `:vpn`, which owns the hotspot session. */
internal object HotspotAccess {
    /** Lives exactly as long as this process. */
    val owner: IBinder = Binder()

    private const val SHIZUKU_WAIT_MS = 15_000L
    private const val ROOT_WAIT_MS = 30_000L // the root manager may ask the user first
    private const val SHIZUKU_V13 = 13

    @Volatile private var pending: CompletableDeferred<IHotspotHelper>? = null
    @Volatile private var waiting: IHotspotHelper? = null

    /** A helper that root or adb started. False when nobody was waiting for it. */
    fun offered(helper: IHotspotHelper): Boolean {
        if (pending?.complete(helper) == true) return true
        waiting = helper
        return false
    }

    fun shizukuRunning(): Boolean = runCatching { Shizuku.pingBinder() && Shizuku.getVersion() >= SHIZUKU_V13 }.getOrDefault(false)

    private fun shizukuAllowed(): Boolean =
        runCatching { Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED }.getOrDefault(false)

    /** Does not ask anyone; a su binary only means that root may be granted. */
    fun state(): AccessState = when {
        waiting?.alive() == true -> AccessState.ROOT
        shizukuRunning() && shizukuAllowed() -> AccessState.SHIZUKU
        rooted() -> AccessState.ROOT
        shizukuRunning() -> AccessState.SHIZUKU_ASK
        else -> AccessState.NONE
    }

    private fun rooted(): Boolean =
        System.getenv("PATH").orEmpty().split(':').plus(listOf("/system/bin", "/system/xbin", "/sbin"))
            .any { it.isNotBlank() && File(it, "su").exists() }

    private fun IHotspotHelper.alive() = asBinder().pingBinder()

    /** Null when access is missing or was refused. */
    suspend fun connect(context: Context, state: AccessState = state()): IHotspotHelper? {
        waiting?.let { helper ->
            waiting = null
            if (helper.alive()) return helper
        }
        return when (state) {
            AccessState.SHIZUKU -> viaShizuku(context)
            AccessState.ROOT -> viaRoot(context)
            else -> null
        }
    }

    private suspend fun viaShizuku(context: Context): IHotspotHelper? {
        val connected = CompletableDeferred<IHotspotHelper?>()
        val arguments = Shizuku.UserServiceArgs(ComponentName(context.packageName, HotspotHelper::class.java.name))
            .daemon(false).processNameSuffix("hotspot").tag("hotspot").version(HotspotWire.VERSION)
        val connection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
                connected.complete(binder?.takeIf(IBinder::pingBinder)?.let(IHotspotHelper.Stub::asInterface))
            }
            override fun onServiceDisconnected(name: ComponentName?) = Unit // the session watches the binder itself
        }
        return try {
            withContext(Dispatchers.Main) { Shizuku.bindUserService(arguments, connection) }
            withTimeoutOrNull(SHIZUKU_WAIT_MS) { connected.await() }
        } catch (e: RuntimeException) {
            null
        }
    }

    private suspend fun viaRoot(context: Context): IHotspotHelper? = withContext(Dispatchers.IO) {
        val offer = CompletableDeferred<IHotspotHelper>()
        pending = offer
        try {
            val process = ProcessBuilder("su", "-c", rootCommand(context)).redirectErrorStream(true).start()
            process.outputStream.close()
            val helper = withTimeoutOrNull(ROOT_WAIT_MS) { offer.await() }
            if (helper == null && !process.waitFor(0, TimeUnit.MILLISECONDS)) process.destroy()
            helper
        } catch (_: java.io.IOException) {
            null
        } finally {
            pending = null
        }
    }

    internal fun rootCommand(context: Context): String {
        fun quote(text: String) = "'" + text.replace("'", "'\\''") + "'"
        val user = Process.myUid() / 100_000
        return "CLASSPATH=${quote(context.applicationInfo.sourceDir)} /system/bin/app_process /system/bin " +
            "--nice-name=weave_hotspot ${HotspotHelperMain::class.java.name} ${quote(context.packageName)} $user >/dev/null 2>&1 &"
    }
}
