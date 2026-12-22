package io.weave.client.ui

import io.weave.client.apps.InstalledApp
import java.util.concurrent.CancellationException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class InstalledAppSearchTest {
    private fun InstalledAppSearch.matching(term: String, check: () -> Unit) = query(term).run(check)

    @Test fun onlyBroadSearchesWaitAndAQueryKeepsItsOriginalScope() {
        val apps = List(2_048) { i -> InstalledApp("fixture.app.$i", "Editor $i", "E", 0) }
        val full = InstalledAppSearch(apps)
        assertEquals(90L, full.query("fixture").debounceMillis)
        full.query("Editor 180").run {}
        val refine = full.query("eDITor 1801")
        assertEquals(0L, refine.debounceMillis)
        assertEquals(90L, full.query("Editor 18").debounceMillis)
        full.query("Editor 445").run {} // Replace the shared prefix before the planned refinement runs.
        assertEquals(listOf(apps[1801]), refine.run {})
        val category = InstalledAppSearch(listOf(apps[18], apps[180]))
        val scoped = category.query("app.18")
        assertEquals(0L, scoped.debounceMillis)
        assertEquals(listOf(apps[18], apps[180]), scoped.run {})
    }

    @Test fun matchesLabelAndPackageWithoutReorderingLargeCatalog() {
        val apps = List(2048) { InstalledApp("fixture.app$it", "Fixture $it", "F", 0) }.toMutableList()
        apps[1023] = InstalledApp("fixture.target", "Anything", "A", 0)
        apps[1025] = InstalledApp("fixture.other", "Target", "T", 0)
        assertEquals(listOf(apps[1023], apps[1025]), matchingInstalledApps(apps, "tArGeT") {})
        assertEquals(emptyList<InstalledApp>(), matchingInstalledApps(apps, "absent") {})
    }

    @Test fun abandonsAStaleSearchBeforeScanningTheFullCatalog() {
        var reads = 0
        val apps = object : AbstractList<InstalledApp>() {
            override val size = 2048
            override fun get(index: Int): InstalledApp {
                reads++
                return InstalledApp("fixture.app$index", "Fixture", "F", 0)
            }
        }
        var checks = 0
        assertThrows(CancellationException::class.java) {
            matchingInstalledApps(apps, "Fixture") {
                if (++checks == 2) throw CancellationException()
            }
        }
        assertEquals(129, reads)
    }

    @Test fun preparedSearchMatchesJvmForMixedUnicodeAndDuplicates() {
        val labels = listOf("Music Player", "编辑器", "Kelvin", "İstanbul", "ſafe", "Σς", "𐐀", "Café", "Editor")
        val apps = List(2048) { InstalledApp("com.example.app.${it % 301}", labels[it % labels.size], "X", 0) }
        val index = InstalledAppSearch(apps)
        for (q in listOf("missing", "mUSic", "k", "i", "s", "σ", "𐐨", "fé", "编辑", "app.17", "", ".", "tOr")) {
            assertEquals(matchingInstalledApps(apps, q) {}, index.matching(q) {})
        }
    }

    @Test fun cancelledIndexBuildDoesNotPublishPartialKeys() {
        val apps = List(2048) { InstalledApp("fixture.app$it", "Editor $it", "E", 0) }
        val index = InstalledAppSearch(apps)
        index.matching("first") {}
        var checks = 0
        assertThrows(CancellationException::class.java) {
            index.matching("app") { if (++checks == 2) throw CancellationException() }
        }
        assertEquals(listOf(apps.last()), index.matching("EDITOR 2047") {})
    }
    @Test fun extendingSelectivePrefixDoesNotRescanEntireCatalogButBackspaceCanExpandAgain() {
        val apps = List(4096) { InstalledApp("pkg.$it", "Editor $it", "E", 0) }
        var reads = 0
        val counted = object : AbstractList<InstalledApp>() {
            override val size = apps.size
            override fun get(index: Int) = apps[index].also { reads++ }
        }
        val search = InstalledAppSearch(counted)
        search.matching("pkg.317") {}
        reads = 0
        assertEquals(listOf(apps[3171]), search.matching("pkg.3171") {})
        assertEquals(0, reads)
        assertEquals(matchingInstalledApps(apps, "pkg.31") {}, search.matching("pkg.31") {})
        assertEquals(matchingInstalledApps(apps, "editor 41") {}, search.matching("editor 41") {})
    }

    @Test fun changingAsciiCaseWhileExtendingASelectiveQueryKeepsTheNarrowedCatalog() {
        val apps = List(2048) { InstalledApp("package.$it", "编辑器 𝕏 Editor $it", "E", 0) }
        var reads = 0
        val counted = object : AbstractList<InstalledApp>() {
            override val size = apps.size
            override fun get(index: Int) = apps[index].also { reads++ }
        }
        val search = InstalledAppSearch(counted)
        search.matching("editor 180") {}
        reads = 0
        assertEquals(listOf(apps[1801]), search.matching("EdITor 1801") {})
        assertEquals(0, reads)
        assertEquals(matchingInstalledApps(apps, "EDITOR 18") {}, search.matching("EDITOR 18") {})
    }

    @Test fun concurrentBroadQueriesBuildTheFoldedCatalogOnlyOnce() {
        val apps = List(2048) { i -> InstalledApp("package.$i", "Editor $i", "E", 0) }
        val reads = java.util.concurrent.atomic.AtomicInteger()
        val counted = object : AbstractList<InstalledApp>() {
            override val size = apps.size
            override fun get(index: Int) = apps[index].also { reads.incrementAndGet() }
        }
        val search = InstalledAppSearch(counted)
        search.matching("seed") {} // first broad query preserves the cold-start path
        reads.set(0)
        val firstBuildEntered = CountDownLatch(1)
        val secondStarted = CountDownLatch(1)
        val release = CountDownLatch(1)
        val first = Thread {
            search.matching("first") {
                firstBuildEntered.countDown()
                release.await(2, TimeUnit.SECONDS)
            }
        }
        first.start()
        assertTrue(firstBuildEntered.await(2, TimeUnit.SECONDS))
        val second = Thread {
            secondStarted.countDown()
            search.matching("second") {}
        }
        second.start()
        assertTrue(secondStarted.await(2, TimeUnit.SECONDS))
        release.countDown()
        first.join(2_000)
        second.join(2_000)
        assertFalse(first.isAlive)
        assertFalse(second.isAlive)
        // One index build plus two result filters: a racing duplicate build would add
        // another full catalog pass.
        assertEquals(apps.size * 3, reads.get())
    }

    @Test fun backspaceRestoresPreviousMatchesAndCorrectionUsesOnlyThatSubset() {
        val apps = List(4096) { InstalledApp("pkg.$it", "Editor $it", "E", 0) }
        var reads = 0
        val counted = object : AbstractList<InstalledApp>() {
            override val size = apps.size
            override fun get(index: Int) = apps[index].also { reads++ }
        }
        val search = InstalledAppSearch(counted)
        val matches = search.matching("Editor 31") {}
        search.matching("Editor 317") {}
        reads = 0
        val backspace = search.query("EDITOR 31")
        assertEquals(0L, backspace.debounceMillis)
        assertSame(matches, backspace.run {})
        val correction = search.query("editor 318")
        assertEquals(0L, correction.debounceMillis)
        assertEquals(matchingInstalledApps(apps, "editor 318") {}, correction.run {})
        assertEquals(0, reads)
    }

    @Test fun cancelledRefinementDoesNotReplaceTheLastCompletedPrefix() {
        val apps = List(2048) { InstalledApp("app.$it", "Editor $it", "E", 0) }
        val search = InstalledAppSearch(apps)
        val completed = search.matching("editor 18") {}
        val refinement = search.query("editor 180")
        var checks = 0
        assertThrows(CancellationException::class.java) {
            refinement.run { if (++checks == 2) throw CancellationException() }
        }
        assertSame(completed, search.query("EDITOR 18").cached)
        assertEquals(null, search.query("editor 180").cached)
        assertEquals(null, InstalledAppSearch(apps.reversed()).query("editor 18").cached)
    }

    @Test fun cachedLargeResultSkipsDelayButDoesNotBypassCancellation() {
        val apps = List(4096) { InstalledApp("pkg.$it", if (it < 900) "Music" else "Reader", "M", 0) }
        val search = InstalledAppSearch(apps)
        val music = search.matching("music") {}
        assertEquals(900, music.size)
        val again = search.query("MUSIC")
        assertEquals(0L, again.debounceMillis)
        assertThrows(CancellationException::class.java) { again.run { throw CancellationException() } }
        assertSame(music, again.run {})
        search.matching("Reader") {}
        assertEquals(90L, search.query("Reader").debounceMillis)
    }

    @Test fun caseEditsAndBackspaceRetainPlatformSemanticsAcrossDifferentScripts() {
        val labels = listOf("Kelvin", "İstanbul", "ſafe", "编辑器", "Σς", "𐐀", "Café", "k")
        val apps = List(2048) { i -> InstalledApp("fixture.$i", labels[i % labels.size] + " $i", "E", 0) }
        val index = InstalledAppSearch(apps)
        for (term in listOf("init", "build", "ſ", "Sa", "sAfE 1", "Kel", "kELV", "k", "İst", "istA", "Σ", "σς", "𐐀", "𐐨 ")) {
            val expected = apps.filter { it.label.contains(term, true) || it.packageName.contains(term, true) }
            assertEquals(term, expected, index.matching(term) {})
        }
    }
}
