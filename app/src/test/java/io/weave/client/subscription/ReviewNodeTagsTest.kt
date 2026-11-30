package io.weave.client.subscription

import org.junit.Assert.*
import org.junit.Test

class ReviewNodeTagsTest {
    @Test fun tagsRoundTripWithoutPermittingControlsOrMarkup() {
        val tags = mapOf("first" to "日本 南", "second" to "Montréal-1")
        assertEquals(tags, ReviewNodeTags.decode(ReviewNodeTags.encode(tags)))
        assertEquals("étiquettes", ReviewNodeTags.normalize("  étiquettes  "))
        assertNull(ReviewNodeTags.normalize("  "))
        for (value in listOf("\t", "a\nb", "a\u202eb", "<tag>", "n".repeat(33), "\uD83D", "🏷", ".")) {
            assertThrows(IllegalArgumentException::class.java) { ReviewNodeTags.normalize(value) }
        }
        assertThrows(IllegalArgumentException::class.java) { ReviewNodeTags.decode("same\ta\nsame\tb") }
        assertThrows(IllegalArgumentException::class.java) {
            ReviewNodeTags.encode((0..ReviewNodeTags.MAX_PER_SOURCE).associate { it.toString() to "tag" })
        }
    }

    @Test fun mixedLabelsRequireExplicitEditOrClear() {
        val mixed = listOf("Work", null, "Travel")
        assertEquals("", ReviewNodeTags.initialBatchDraft(mixed))
        assertEquals("", ReviewNodeTags.initialBatchDraft(listOf("Work", null)))
        assertEquals("Work", ReviewNodeTags.initialBatchDraft(listOf("Work", "Work")))
        assertFalse(ReviewNodeTags.batchChanges(mixed, null, edited = false))
        assertTrue(ReviewNodeTags.batchChanges(mixed, null, edited = true))
        assertTrue(ReviewNodeTags.batchChanges(mixed, "Work", edited = true))
        assertFalse(ReviewNodeTags.batchChanges(listOf("Work", "Work"), "Work", edited = true))
        assertFalse(ReviewNodeTags.batchChanges(listOf(null, null), null, edited = true))
    }

    @Test fun rawPayloadNeedsExactIndexAlignmentAndUniqueStableIds() {
        val stored = listOf(StoredNode("node1", "Tokyo", "SOCKS5"), StoredNode("node2", "Paris", "socks5"))
        val rows = listOf(mapOf("name" to "Tokyo", "type" to "socks5"), mapOf("name" to "Paris", "type" to "socks5"))
        assertEquals(stored, ReviewNodeTags.orderedIdentities(stored, rows))
        assertNull(ReviewNodeTags.orderedIdentities(stored, rows.reversed()))
        assertNull(ReviewNodeTags.orderedIdentities(stored, rows.take(1)))
        assertNull(ReviewNodeTags.orderedIdentities(listOf(stored[0], stored[1].copy(id="node1")), rows))
        assertNull(ReviewNodeTags.orderedIdentities(stored, listOf(rows[0], rows[1] + ("type" to "ss"))))
    }
}
