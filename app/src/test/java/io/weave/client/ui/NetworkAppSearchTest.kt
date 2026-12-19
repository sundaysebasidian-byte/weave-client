package io.weave.client.ui

import io.weave.client.apps.InstalledApp
import org.junit.Assert.assertEquals
import org.junit.Test

class NetworkAppSearchTest {
    @Test fun stopsAfterTheTwelfthMatchInLauncherOrder() {
        var reads = 0
        val apps = object : AbstractList<InstalledApp>() {
            override val size = 4_096
            override fun get(index: Int): InstalledApp {
                reads++
                return InstalledApp("org.example.app$index", "Reader $index", "R", 0L)
            }
        }
        assertEquals(emptyList<InstalledApp>(), findExceptionApps(apps, "  "))
        assertEquals((0..11).map { "Reader $it" }, findExceptionApps(apps, " READER ").map { it.label })
        assertEquals(12, reads)
        assertEquals("Reader 4095", findExceptionApps(apps, "APP4095").single().label)
    }

    @Test fun labelAndPackageKeepCaseInsensitiveUnicodeMatching() {
        val apps = listOf("İstanbul", "🧵 设计", "Leser", "Βιβλίο").mapIndexed { i, label ->
            InstalledApp("org.example.app$i", label, "A", 0L)
        }
        for (term in listOf("i", "🧵", "设计", "LESER", "βιβλίο", "EXAMPLE.APP2", "notfound")) {
            val expected = apps.filter { it.label.contains(term, true) || it.packageName.contains(term, true) }
            assertEquals(expected, findExceptionApps(apps, term))
        }
    }
}
