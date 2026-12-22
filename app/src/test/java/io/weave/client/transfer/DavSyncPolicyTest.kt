package io.weave.client.transfer

import java.net.URI
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DavSyncPolicyTest {
    private val old = "weave-1000000000001-000000000001.weavebackup"
    private val mine = "weave-1000000000002-000000000002.weavebackup"
    private val other = "weave-1000000000003-000000000003.weavebackup"

    @Test fun aFileFromAnEarlierPasswordIsFetchedOnceAndSupersededByTheNextUpload() {
        // Turning sync off and on again forgets which files were uploaded from here.
        assertEquals(old, DavSyncPolicy.nextIncoming(listOf(old), emptySet(), null, null))
        assertNull(DavSyncPolicy.nextIncoming(listOf(old), emptySet(), null, unreadable = old))
        assertTrue(DavSyncPolicy.needsAttention(old, emptySet()))
        assertFalse(DavSyncPolicy.needsAttention(old, setOf(mine)))
        // A newer file from another device is still picked up, and still reported if it stays closed.
        assertEquals(other, DavSyncPolicy.nextIncoming(listOf(other, mine, old), setOf(mine), null, unreadable = old))
        assertTrue(DavSyncPolicy.needsAttention(other, setOf(mine)))
        assertFalse(DavSyncPolicy.needsAttention(null, emptySet()))
    }

    @Test fun listedNamesMatchTheTypedDirectoryAfterDecoding() {
        val typed = URI("https://example.org/dav/备份/")
        assertTrue(DavSyncPolicy.isInside(typed, mine, URI("https://example.org/dav/%E5%A4%87%E4%BB%BD/$mine")))
        for (other in listOf("https://example.org/dav/$mine", "https://example.org/dav/%E5%A4%87%E4%BB%BD/$mine?x",
            "http://example.org/dav/%E5%A4%87%E4%BB%BD/$mine", "https://evil.example/dav/%E5%A4%87%E4%BB%BD/$mine")) {
            assertFalse(other, DavSyncPolicy.isInside(typed, mine, URI(other)))
        }
    }
}
