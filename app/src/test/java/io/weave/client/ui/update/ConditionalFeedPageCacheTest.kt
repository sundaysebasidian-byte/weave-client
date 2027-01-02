package io.weave.client.ui.update

import java.io.IOException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

class ConditionalFeedPageCacheTest {
    private fun fresh(value: String, tag: String? = "\"page\"", retain: Boolean = true) =
        ConditionalFeedPageCache.Reply.Fresh(value, tag, retain)

    @Test fun revalidatesBeforeReusingAndReplacesChangedRepresentation() = runBlocking {
        val cache = ConditionalFeedPageCache<String>(4)
        cache.beginScope("0.8.42")
        assertEquals("first", cache.get(1) { assertNull(it); fresh("first") })
        assertEquals("first", cache.get(1) {
            assertEquals("\"page\"", it)
            ConditionalFeedPageCache.Reply.Unchanged
        })
        assertEquals("new", cache.get(1) {
            assertEquals("\"page\"", it)
            fresh("new", "W/\"changed\"")
        })
        assertEquals("new", cache.get(1) {
            assertEquals("W/\"changed\"", it)
            ConditionalFeedPageCache.Reply.Unchanged
        })
    }

    @Test fun neverUsesAStalePageAfterFailureOrUnknownValidator() {
        val cache = ConditionalFeedPageCache<String>(4)
        cache.beginScope("0.8.42")
        runBlocking { cache.get(1) { fresh("old") } }
        assertThrows(IOException::class.java) {
            runBlocking { cache.get(1) { throw IOException("network") } }
        }
        assertThrows(FeedFailure::class.java) {
            runBlocking { cache.get(2) {
                assertNull(it)
                ConditionalFeedPageCache.Reply.Unchanged
            } }
        }
        runBlocking {
            cache.get(1) { assertEquals("\"page\"", it); fresh("no tag", null) }
            cache.get(1) { assertNull(it); fresh("invalid", "not-quoted") }
            cache.get(1) { assertNull(it); fresh("oversized", retain = false) }
            cache.get(1) { assertNull(it); fresh("next") }
        }
    }

    @Test fun scopesAndEvictsByLeastRecentlyUsedPage() = runBlocking {
        val cache = ConditionalFeedPageCache<String>(2)
        cache.beginScope("0.8.42")
        cache.get(1) { fresh("one") }
        cache.get(2) { fresh("two") }
        cache.get(1) { ConditionalFeedPageCache.Reply.Unchanged }
        cache.get(3) { fresh("three") }
        cache.get(2) { assertNull(it); fresh("two again") }
        cache.beginScope("0.8.43")
        cache.get(3) { assertNull(it); fresh("new scope") }
        assertEquals("new scope", cache.get(3) { ConditionalFeedPageCache.Reply.Unchanged })
    }
}
