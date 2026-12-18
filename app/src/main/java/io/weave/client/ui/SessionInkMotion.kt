package io.weave.client.ui

import kotlin.math.log10

/** A finite brush-light pass driven only by increasing counters of the visible tunnel. */
internal class SessionInkMotion {
    private var previousUp: Long? = null
    private var previousDown: Long? = null
    private var elapsed = 0f
    private var duration = 0f
    private var level = 0f

    val active: Boolean get() = duration > 0f
    val progress: Float get() = if (active) elapsed / duration else 0f
    val strength: Float get() {
        val t = progress
        return if (!active) 0f else level * ease(t / 0.20f) * ease((1f - t) / 0.40f)
    }

    fun observe(upload: Long, download: Long): Boolean {
        val beforeUp = previousUp
        val beforeDown = previousDown
        previousUp = upload
        previousDown = download
        if (beforeUp == null || beforeDown == null || upload < beforeUp || download < beforeDown) {
            stop()
            return false
        }
        val upDelta = upload - beforeUp
        val downDelta = download - beforeDown
        if (upDelta == 0L && downDelta == 0L) return active

        // Double before adding avoids overflow when either actual cumulative counter is large.
        val bytes = upDelta.toDouble() + downDelta.toDouble()
        val load = (log10(1.0 + bytes / 1024.0) / 4.0).toFloat().coerceIn(0f, 1f)
        val nextLevel = 0.24f + 0.68f * load
        if (!active) {
            duration = 1.35f - 0.46f * load
            level = nextLevel
        } else if (progress >= 0.72f) {
            // Continue the current pass smoothly and carry the next observed burst into the new pass.
            pendingLevel = maxOf(pendingLevel, nextLevel)
            pendingDuration = 1.35f - 0.46f * loadForLevel(pendingLevel)
        } else {
            level = maxOf(level, nextLevel)
        }
        return true
    }

    private var pendingLevel = 0f
    private var pendingDuration = 0f

    fun advance(seconds: Float) {
        if (!active || seconds <= 0f) return
        elapsed += seconds
        if (elapsed >= duration) {
            if (pendingDuration > 0f) {
                elapsed = 0f
                duration = pendingDuration
                level = pendingLevel
                pendingLevel = 0f
                pendingDuration = 0f
            } else {
                stop()
            }
        }
    }

    private fun stop() {
        elapsed = 0f
        duration = 0f
        level = 0f
        pendingLevel = 0f
        pendingDuration = 0f
    }

    private fun loadForLevel(value: Float): Float = (value - 0.24f) / 0.68f

    private fun ease(x: Float): Float {
        val t = x.coerceIn(0f, 1f)
        return t * t * (3f - 2f * t)
    }
}
