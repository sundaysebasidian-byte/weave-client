package io.weave.client.ui

/** This is only the expiry display; the store and core remain responsible for access decisions. */
internal suspend fun tickGrantCountdown(
    lastExpiry: Long?, clock: () -> Long, publish: (Long) -> Unit, sleep: suspend (Long) -> Unit,
) {
    if (lastExpiry == null) return
    while (true) {
        val now = clock()
        publish(now)
        if (now >= lastExpiry) return
        sleep(minOf(1_000L, lastExpiry - now))
    }
}
