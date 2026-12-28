package io.weave.client.data

import android.content.SharedPreferences
import io.weave.client.domain.RouteKind
import java.lang.reflect.Proxy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AppRouteStoreReadTest {
    @Test fun eachReadUsesOneSnapshotAndPreservesSortedRoutesAndDefaults() {
        val (acquire, acquisitions) = fixture(setOf("fixture.zulu", "fixture.alpha"))
        val loaded = AppRouteStore.readAll(acquire)
        assertEquals(1, acquisitions())
        assertEquals(listOf("fixture.alpha", "fixture.zulu"), loaded.map { it.packageName })
        assertEquals(RouteKind.FIXED, loaded.last().target.kind)
        assertEquals("node", loaded.last().target.nodeId)
        assertEquals("?", loaded.first().monogram)
        assertEquals(0xFFE3F0FF, loaded.first().tint)
        assertEquals("DIRECT", loaded.first().target.label)
        assertEquals(loaded, AppRouteStore.readAll(acquire, strict = true))
        assertEquals(2, acquisitions())
    }

    @Test fun normalReadFiltersIncompleteRowsButBackupRejectsTheSameSnapshot() {
        val (acquire, acquisitions) = fixture(setOf("fixture.alpha", "fixture.missing", "invalid"))
        assertEquals(listOf("fixture.alpha"), AppRouteStore.readAll(acquire).map { it.packageName })
        assertEquals(1, acquisitions())
        val failure = runCatching { AppRouteStore.readAll(acquire, strict = true) }.exceptionOrNull()
        assertTrue(failure is IllegalStateException)
        assertEquals("应用分流无法完整读取，已停止备份", failure?.message)
        assertEquals(2, acquisitions())
    }

    @Test fun backupStopsReadingPreferencesAtFirstIncompleteRow() {
        val calls = mutableListOf<String>()
        val type = SharedPreferences::class.java
        val prefs = Proxy.newProxyInstance(type.classLoader, arrayOf(type)) { _, method, args ->
            when (method.name) {
                "getStringSet" -> linkedSetOf("bad.missing", "later.valid")
                "getString" -> null.also { calls += args[0] as String }
                else -> error("Unexpected preferences call: ${method.name}")
            }
        } as SharedPreferences
        org.junit.Assert.assertThrows(IllegalStateException::class.java) { AppRouteStore.readAll({ prefs }, strict = true) }
        assertEquals(listOf("route.bad.missing.kind"), calls)
    }

    @Test fun equalCaseFoldedAppLabelsKeepDeterministicPackageOrderAcrossSnapshots() {
        val (first, firstAcquisitions) = fixture(linkedSetOf("fixture.zulu", "fixture.alpha"), tiedLabels = true)
        val (second, secondAcquisitions) = fixture(linkedSetOf("fixture.alpha", "fixture.zulu"), tiedLabels = true)
        val a = AppRouteStore.readAll(first)
        val b = AppRouteStore.readAll(second, strict = true)
        assertEquals(listOf("fixture.alpha", "fixture.zulu"), a.map { it.packageName })
        assertEquals(a, b)
        assertEquals(1, firstAcquisitions())
        assertEquals(1, secondAcquisitions())
        assertEquals(RouteKind.DIRECT, a.first().target.kind)
        assertEquals(RouteKind.FIXED, a.last().target.kind)
        assertEquals("node", a.last().target.nodeId)
    }

    private fun fixture(packages: Set<String>, tiedLabels: Boolean = false): Pair<() -> SharedPreferences, () -> Int> {
        var count = 0
        val values = mapOf(
            "route.packages" to packages,
            "route.fixture.alpha.kind" to "DIRECT",
            "route.fixture.alpha.name" to "alpha",
            "route.fixture.zulu.kind" to "FIXED",
            "route.fixture.zulu.name" to (if (tiedLabels) "Alpha" else "Zulu"),
            "route.fixture.zulu.subscription" to "sub",
            "route.fixture.zulu.node" to "node",
            "route.fixture.missing.kind" to "FIXED",
        )
        val type = SharedPreferences::class.java
        return {
            count++
            Proxy.newProxyInstance(type.classLoader, arrayOf(type)) { _, method, args ->
                when (method.name) {
                    "getStringSet", "getString", "getLong" -> values[args[0] as String] ?: args[1]
                    else -> error("Unexpected preferences call: ${method.name}")
                }
            } as SharedPreferences
        } to { count }
    }
}
