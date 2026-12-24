package io.weave.client.core.vpn

import android.app.ActivityManager
import android.content.Context
import android.os.Build
import android.os.PowerManager
import java.util.Locale

internal enum class BackgroundGuide { VIVO, XIAOMI, OPPO, HUAWEI, SAMSUNG, ANDROID }

internal fun backgroundGuide(manufacturer: String, brand: String): BackgroundGuide {
    for (value in listOf(brand, manufacturer)) {
        when (value.trim().lowercase(Locale.ROOT)) {
            "vivo", "iqoo" -> return BackgroundGuide.VIVO
            "xiaomi", "redmi", "poco" -> return BackgroundGuide.XIAOMI
            "oppo", "oneplus", "realme" -> return BackgroundGuide.OPPO
            "huawei", "honor" -> return BackgroundGuide.HUAWEI
            "samsung" -> return BackgroundGuide.SAMSUNG
        }
    }
    return BackgroundGuide.ANDROID
}

internal data class GuardDevice(
    val restricted: Boolean? = null,
    val idleExempt: Boolean? = null,
    /** Newest first. */
    val interruptions: List<GuardEvent> = emptyList(),
) {
    companion object {
        fun read(context: Context): GuardDevice {
            val background = if (Build.VERSION.SDK_INT >= 28) runCatching {
                context.getSystemService(ActivityManager::class.java)?.isBackgroundRestricted
            }.getOrNull() else null
            val battery = runCatching {
                context.getSystemService(PowerManager::class.java)?.isIgnoringBatteryOptimizations(context.packageName)
            }.getOrNull()
            return GuardDevice(background, battery, ConnectionGuard(context).interruptions())
        }
    }
}
