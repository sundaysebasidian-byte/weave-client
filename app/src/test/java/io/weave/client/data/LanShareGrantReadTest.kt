package io.weave.client.data

import android.content.SharedPreferences
import java.lang.reflect.Proxy
import org.junit.Assert.*
import org.junit.Test

class LanShareGrantReadTest {
    @Test fun currentBootReadsOneSnapshotAndOldBootDoesNotOpenPayload() {
        var snapshots = 0
        var epochs = 0
        val keys = mutableListOf<String>()
        val read = {
            snapshots++
            val type = SharedPreferences::class.java
            Proxy.newProxyInstance(type.classLoader, arrayOf(type)) { _, _, args ->
                (args[0] as String).let { key ->
                    keys += key
                    when (key) { "boot" -> 17; "profile" -> "current"; "active" -> "fixture"; else -> error(key) }
                }
            } as SharedPreferences
        }
        val epoch = { epochs++; "current" }
        assertNull(LanShareGrantStore.activeGrantPayload(-1, read, epoch))
        assertEquals(0, snapshots)
        assertNull(LanShareGrantStore.activeGrantPayload(16, read, epoch))
        assertEquals(0, epochs)
        assertEquals(listOf("boot"), keys)
        keys.clear()
        assertEquals("fixture", LanShareGrantStore.activeGrantPayload(17, read, epoch))
        assertEquals(2, snapshots)
        assertEquals(1, epochs)
        assertEquals(listOf("boot", "profile", "active"), keys)
        keys.clear()
        assertNull(LanShareGrantStore.activeGrantPayload(17, read) { "restored" })
        assertFalse("active" in keys)
    }
}
