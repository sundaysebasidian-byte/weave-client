package io.weave.client.subscription

import java.util.concurrent.CancellationException
import org.junit.Test
import org.junit.Assert.*

class CmfaCatalogueLifecycleTest {
    private val dir = "vnd.android.document/directory"
    private val root = CmfaDocument("/", "Root", dir)
    private val profile = CmfaDocument("/00000000-0000-0000-0000-000000000001", "Maths", dir)
    private fun config(id: String) = CmfaDocument("$id/config.yaml", "config.yaml", "text/yaml")
    @Test fun mixedRootIgnoresNonProfilesWithoutOpeningThem() {
        val seen = mutableListOf<String>()
        val result = CmfaProfileCatalogue.records("/", root, { id ->
            seen += id
            if (id == "/") listOf(CmfaDocument("/archive", "Archive", dir), profile) else listOf(config(id))
        }, { error("not selected") })
        assertEquals(listOf("Maths"), result.map { it.entry.name })
        assertEquals(listOf("/",profile.id), seen)
        assertThrows(IllegalArgumentException::class.java) {
            CmfaProfileCatalogue.records("/archive", CmfaDocument("/archive","Archive",dir), { error("not queried") }, { error("not read") })
        }
    }
    @Test fun repeatedProviderRowsAreNotSelectableTwice() {
        var queries=0
        val result = CmfaProfileCatalogue.records("/", root, { id ->
            if (id == "/") listOf(profile,profile) else { queries++; listOf(config(id)) }
        }, { error("not selected") })
        assertEquals(1,queries); assertEquals(1,result.size)
    }
    @Test fun cancellationDoesNotBecomeAnUnavailableSubscription() {
        val abort = CancellationException("no longer browsing")
        assertSame(abort, assertThrows(CancellationException::class.java) {
            CmfaProfileCatalogue.records(profile.id,profile,{ throw abort },{ error("not read") })
        })
        assertFalse(CmfaProfileCatalogue.records(profile.id,profile,{ throw SecurityException() },{ error("not read") }).single().entry.available)
    }
    @Test fun previewMatchesTheStoredNameWhenTruncationEndsOnWhitespace() {
        val prefix = "名".repeat(79)
        for (space in listOf(" ", "\u00a0", "\u3000")) {
            val source = prefix + space + "后续"
            val record = CmfaProfileCatalogue.records(profile.id, profile.copy(name = source),
                { listOf(config(it)) }, { error("not read") }).single()
            assertEquals(prefix, record.entry.name)
        }
    }
    @Test fun previewNameMatchesPortableSubscriptionName() {
        for ((name,expected) in listOf("   " to "Imported subscription", "x".repeat(79)+"🙂" to "x".repeat(79), " 中文 " to "中文")) {
            val result = CmfaProfileCatalogue.records(profile.id,profile.copy(name=name), { listOf(config(it)) },{ error("not read") })
            assertEquals(expected,result.single().entry.name)
        }
    }
}
