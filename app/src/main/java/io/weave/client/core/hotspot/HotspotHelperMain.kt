package io.weave.client.core.hotspot

import android.annotation.SuppressLint
import android.annotation.TargetApi
import android.content.AttributionSource
import android.os.Binder
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.os.Looper
import android.os.Process
import kotlin.system.exitProcess

/**
 * Entry point for root and adb: `CLASSPATH=<apk> app_process /system/bin <this class> <package> <user>`.
 * Hands the helper to Weave through [HotspotHelperProvider], then waits to be used.
 */
@SuppressLint("PrivateApi", "DiscouragedPrivateApi", "BlockedPrivateApi")
@TargetApi(Build.VERSION_CODES.TIRAMISU)
internal object HotspotHelperMain {
    @JvmStatic
    fun main(args: Array<String>) {
        HotspotSystem.becomeShell()
        Looper.prepareMainLooper()
        val (packageName, user) = args
        val helper = HotspotHelper()
        val owner = runCatching { offer(packageName, user.toInt(), helper) }.getOrNull()
        if (owner == null) exitProcess(3)
        try {
            owner.linkToDeath({ helper.destroy() }, 0)
        } catch (_: android.os.RemoteException) {
            exitProcess(3)
        }
        Looper.loop()
    }

    private fun offer(packageName: String, user: Int, helper: IBinder): IBinder? {
        val authority = "$packageName.hotspot"
        val activityManager = Class.forName("android.app.ActivityManager").getMethod("getService").invoke(null)!!
        val holder = Class.forName("android.app.IActivityManager").getMethod(
            "getContentProviderExternal", String::class.java, Int::class.javaPrimitiveType, IBinder::class.java, String::class.java,
        ).invoke(activityManager, authority, user, Binder(), "weave-hotspot") ?: return null
        val provider = holder.javaClass.getField("provider").get(holder) ?: return null
        val caller = AttributionSource.Builder(Process.myUid()).setPackageName(HotspotSystem.SHELL).build()
        val reply = Class.forName("android.content.IContentProvider").getMethod(
            "call", AttributionSource::class.java, String::class.java, String::class.java, String::class.java, Bundle::class.java,
        ).invoke(provider, caller, authority, HotspotHelperProvider.OFFER, null, Bundle().apply {
            putBinder(HotspotHelperProvider.HELPER, helper)
        }) as? Bundle
        return reply?.getBinder(HotspotHelperProvider.OWNER)
    }
}
