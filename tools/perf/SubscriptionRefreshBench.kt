package io.weave.client.ui

import io.weave.client.domain.Subscription
import io.weave.client.subscription.SubscriptionReviewRequiredException
import kotlinx.coroutines.runBlocking
import kotlin.system.measureNanoTime

/** Host-only progress publication and library lookups. No repository, network, or Compose runtime. */
fun main() = runBlocking {
    val sources = List(512) { Subscription("id-$it", "Source $it", 1, remote = true) }
    for (stride in listOf(1, 16)) {
        var checked = 0L
        suspend fun batch() {
            val progress = SubscriptionRefreshBatch.run(sources, refresh = {
                if (it == "id-4") throw SubscriptionReviewRequiredException()
            }, onUpdated = {}) { current, snapshot ->
                val size = snapshot.results.size
                if (current != null || size % stride != 0) return@run
                val lookup = subscriptionRefreshLookup(snapshot.results)
                val state = SubscriptionRefreshState(running = true, results = snapshot.results)
                check(state.reviewCount == if (size > 4) 1 else 0)
                val sample = (size - 1) / 2
                check(lookup(sources[sample].id) === snapshot.results[sample])
                check(lookup(sources.last().id) === snapshot.results.getOrNull(sources.lastIndex))
                checked += size + state.reviewCount
            }
            check(progress.completed == sources.size - 1 && progress.reviewCount == 1)
        }
        repeat(20) { batch() }
        checked = 0L
        val samples = List(31) { measureNanoTime { repeat(4) { batch() } } / 4 }.sorted()
        println("stride=$stride median_ns_per_batch=${samples[15]} checksum=$checked")
    }
}
