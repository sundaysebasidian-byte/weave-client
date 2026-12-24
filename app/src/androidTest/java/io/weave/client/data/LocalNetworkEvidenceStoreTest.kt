package io.weave.client.data

import android.content.Context
import android.content.ContextWrapper
import android.content.pm.ApplicationInfo
import androidx.test.platform.app.InstrumentationRegistry
import io.weave.client.domain.Ipv6Mode
import java.nio.file.Files
import org.junit.Assert.*
import org.junit.Test

/** Disposable local state only; no listeners or VPN start. */
class LocalNetworkEvidenceStoreTest {
    private fun withLocalSettings(run: (Context) -> Unit) {
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        val root = Files.createTempDirectory(app.cacheDir.toPath(), "local-network-evidence").toFile()
        val context = object : ContextWrapper(app) {
            override fun getApplicationContext(): Context = this
            override fun getNoBackupFilesDir() = root
            override fun getApplicationInfo() = ApplicationInfo(app.applicationInfo).apply { dataDir = root.absolutePath }
        }
        try { run(context) } finally { root.deleteRecursively() }
    }

    @Test fun renamingDoesNotChangeAuthorityOrReviveExpiredOrRevokedGrants() = withLocalSettings { context ->
        var nowMs = 5_000L
        var bootId = 7
        val open = { LanShareGrantStore(context, now = { nowMs }, boot = { bootId }) }
        val store = open()
        val unnamed = store.create(null, 60_000, 1024)
        val named = store.create(null, 1_000, 2048, label = " Desk ")
        assertEquals(mapOf(named.user to "Desk"), open().activeLabels())
        assertTrue(store.rename(named.user, "Tablet"))
        assertEquals(named.copy(label = "Tablet"), open().active().single { it.user == named.user })
        assertTrue(store.rename(named.user, ""))
        assertTrue(open().activeLabels().isEmpty())
        nowMs += 1_000
        assertFalse(store.rename(named.user, "Expired"))
        assertTrue(store.rename(unnamed.user, "Laptop"))
        store.remove(unnamed.user)
        assertFalse(store.rename(unnamed.user, "Gone"))
        store.create(null, 60_000, 2048, label = "Previous boot")
        bootId++
        assertTrue(open().activeLabels().isEmpty())
    }

    @Test fun malformedIpModeRecoversWithoutTurningOnAppBypass() = withLocalSettings { context ->
        val prefs = context.crossProcessPreferences("runtime_settings_v1")
        val store = RuntimeSettingsStore(context)
        store.setBypassDirectApps(true)
        assertTrue(prefs.edit().putInt("ipv6_mode", 1280).commit())
        assertEquals(Ipv6Mode.DUAL_STACK, store.networkPreferences().ipv6Mode)
        assertFalse(store.networkPreferences().bypassDirectApps)
        assertTrue(prefs.edit().putString("ipv6_mode", "not_a_mode").commit())
        assertFalse(store.networkPreferences().bypassDirectApps)
        store.setIpv6Mode(Ipv6Mode.IPV6_ONLY)
        assertEquals(Ipv6Mode.IPV6_ONLY, RuntimeSettingsStore(context).networkPreferences().ipv6Mode)
    }

    @Test fun aWeekAndThirtyTwoDevicesAreTheLimits() = withLocalSettings { context ->
        var nowMs = 5_000L
        val store = LanShareGrantStore(context, now = { nowMs }, boot = { 7 })
        val week = 7 * 24 * 3_600_000L
        assertThrows(IllegalArgumentException::class.java) { store.create(null, week + 1, 1024) }
        repeat(32) { store.create(null, week, 1024) }
        assertThrows(IllegalStateException::class.java) { store.create(null, 60_000, 1024) }
        nowMs += week - 1
        assertEquals(32, store.active().size)
        nowMs++
        assertTrue(store.active().isEmpty())
        store.create(null, 60_000, 1024)
    }
}
