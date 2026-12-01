package io.weave.client.ui

import io.weave.client.apps.InstalledApp
import java.util.concurrent.CancellationException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class InstalledAppSearchTest {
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
}
