package io.weave.client.ui

internal enum class DashboardMotion { HOME_LIST, PAGER, DOCK }

/** Raw dock scrubbing is not reported as a PagerState scroll. Each producer releases only itself. */
internal class DashboardScrollGate(private val sink: (Boolean) -> Unit) {
    private val active = java.util.EnumSet.noneOf(DashboardMotion::class.java)

    fun set(source: DashboardMotion, moving: Boolean) {
        val wasIdle = active.isEmpty()
        if (moving) active.add(source) else active.remove(source)
        if (wasIdle != active.isEmpty()) sink(!active.isEmpty())
    }

    fun reset() {
        if (active.isNotEmpty()) {
            active.clear()
            sink(false)
        }
    }
}
