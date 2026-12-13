package io.weave.client.apps

import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PickerIconCacheTest {
    @Test fun recentAndMissingIconsSurviveUntilEviction() = runBlocking {
        val reads = mutableListOf<String>()
        val cache = PickerIconCache(2, Dispatchers.Unconfined) { key: String ->
            reads += key
            key.takeUnless { it == "gone" }
        }
        assertEquals("a", cache.get("a"))
        assertNull(cache.get("gone"))
        assertEquals("a", cache.get("a"))
        assertEquals("b", cache.get("b"))
        assertNull(cache.get("gone"))
        assertNull(cache.get("gone"))
        assertEquals(listOf("a", "gone", "b", "gone"), reads)
    }

    @Test fun firstPaintLookupNeverLoadsAndTracksEviction() = runBlocking {
        var loads = 0
        val cache = PickerIconCache(1, Dispatchers.Unconfined) { key: Int -> loads++; "icon$key" }
        assertNull(cache.cachedImage(7))
        assertEquals(0, loads)
        cache.get(7)
        repeat(20) { assertEquals("icon7", cache.cachedImage(7)) }
        assertEquals(1, loads)
        cache.get(8)
        assertNull(cache.cachedImage(7))
        assertEquals(2, loads)
    }

    @Test fun warmVisibleAndMissingIconsNeedOneLookupEach() = runBlocking {
        class Key(val id: Int) {
            var hashes = 0
            override fun hashCode(): Int { hashes++; return id }
        }
        val found = Key(1)
        val missing = Key(2)
        var reads = 0
        val cache = PickerIconCache(32, Dispatchers.Unconfined) { key: Key ->
            reads++
            key.id.takeIf { it == 1 }
        }
        assertEquals(1, cache.get(found))
        assertNull(cache.get(missing))
        found.hashes = 0
        missing.hashes = 0
        repeat(200) {
            assertEquals(1, cache.get(found))
            assertNull(cache.get(missing))
        }
        assertEquals(2, reads)
        assertEquals(200, found.hashes)
        assertEquals(200, missing.hashes)
    }

    @Test fun simultaneousVisibleRowsRespectWorkerLimit() = runBlocking {
        val started = CountDownLatch(2)
        val active = AtomicInteger()
        val peak = AtomicInteger()
        val cache = PickerIconCache(32, Dispatchers.IO.limitedParallelism(2)) { key: Int ->
            peak.accumulateAndGet(active.incrementAndGet(), ::maxOf)
            try {
                started.countDown()
                assertTrue(started.await(5, TimeUnit.SECONDS))
                key
            } finally {
                active.decrementAndGet()
            }
        }
        assertEquals((0..49).toList(), (0..49).map { async { cache.get(it) } }.awaitAll())
        assertEquals(2, peak.get())
    }

    @Test fun concurrentRowsShareTheSameLoadEvenWhenTheIconIsMissing() = runBlocking {
        Executors.newFixedThreadPool(2).asCoroutineDispatcher().use { workers ->
            for (result in listOf("icon", null)) {
                val reads = AtomicInteger()
                val entered = CountDownLatch(1)
                val release = CountDownLatch(1)
                val cache = PickerIconCache(4, workers) { _: Int ->
                    if (reads.incrementAndGet() == 1) {
                        entered.countDown()
                        assertTrue(release.await(5, TimeUnit.SECONDS))
                        result
                    } else "stale"
                }
                val first = async(start = CoroutineStart.UNDISPATCHED) { cache.get(7) }
                try {
                    assertTrue(entered.await(5, TimeUnit.SECONDS))
                    val second = async(start = CoroutineStart.UNDISPATCHED) { cache.get(7) }
                    // The second worker has processed that request before the first read ends.
                    val reached = CountDownLatch(1)
                    workers.executor.execute { reached.countDown() }
                    assertTrue(reached.await(5, TimeUnit.SECONDS))
                    release.countDown()
                    assertEquals(listOf(result, result), awaitAll(first, second))
                    assertEquals(result, cache.get(7))
                    assertEquals(1, reads.get())
                } finally {
                    release.countDown()
                }
            }
        }
    }

    @Test fun aFailedLoadDoesNotPoisonTheNextRequest() = runBlocking {
        var reads = 0
        val cache = PickerIconCache(1, Dispatchers.Unconfined) { _: Int ->
            if (++reads == 1) error("fixture")
            "recovered"
        }
        assertTrue(runCatching { cache.get(1) }.exceptionOrNull() is IllegalStateException)
        assertEquals("recovered", cache.get(1))
        assertEquals(2, reads)
    }
}
