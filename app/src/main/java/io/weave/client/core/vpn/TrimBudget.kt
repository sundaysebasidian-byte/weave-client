package io.weave.client.core.vpn

import android.content.ComponentCallbacks2

/** CMFA requests an asynchronous Go GC. Coalesce bursts, including when clients rebind. */
internal class TrimBudget {
    private var previous: Long? = null

    fun acquire(level: Int, now: Long): Boolean {
        if (!isPressure(level)) return false
        val last = previous
        if (last != null && now - last < 60_000L) return false
        previous = now
        return true
    }

    companion object {
        @Suppress("DEPRECATION")
        fun isPressure(level: Int) =
            level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND ||
                level in ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW..ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL
    }
}
