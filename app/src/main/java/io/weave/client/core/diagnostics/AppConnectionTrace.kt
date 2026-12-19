package io.weave.client.core.diagnostics

/** Opt-in, bounded in-memory observations. No destination addresses or payloads are retained. */
object AppConnectionTrace {
    const val CAPACITY = 64
    const val DURATION_MS = 120_000L
    data class Entry(val uid: Int, val protocol: Int, val port: Int, val atMillis: Long)
    @Volatile var enabled: Boolean = false
        private set
    private val entries = ArrayDeque<Entry>()

    private var deadline = 0L
    private lateinit var elapsedMillis: () -> Long

    @Synchronized fun start(until: Long, elapsedMillis: () -> Long) {
        entries.clear()
        deadline = until
        this.elapsedMillis = elapsedMillis
        enabled = elapsedMillis() < until
    }

    // Android can suspend delayed callbacks during sleep. Check elapsed time on access too.
    @Synchronized internal fun active(): Boolean {
        if (enabled && elapsedMillis() >= deadline) stop()
        return enabled
    }

    @Synchronized fun stop() { enabled = false; entries.clear() }
    @Synchronized fun clear() { entries.clear() }
    @Synchronized fun snapshot(): List<Entry> = if (active()) entries.toList().asReversed() else emptyList()

    @Synchronized fun record(uid: Int, protocol: Int, port: Int, now: Long = System.currentTimeMillis()) {
        if (!active() || uid <= 0 || port !in 1..65535) return
        val previous = entries.lastOrNull()
        if (previous != null && previous.uid == uid && previous.protocol == protocol &&
            previous.port == port && now >= previous.atMillis &&
            now - previous.atMillis in 0L until 1_000L) return
        if (entries.size >= CAPACITY) entries.removeFirst()
        entries.addLast(Entry(uid, protocol, port, now))
    }
}
