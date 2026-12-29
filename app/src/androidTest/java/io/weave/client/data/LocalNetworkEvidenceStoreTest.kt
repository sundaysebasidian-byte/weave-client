package io.weave.client.data

import android.content.Context
import android.content.ContextWrapper
import android.content.pm.ApplicationInfo
import androidx.test.platform.app.InstrumentationRegistry
import io.weave.client.domain.Ipv6Mode
import io.weave.client.routing.NodeRef
import io.weave.client.security.SecretBox
import org.json.JSONArray
import org.json.JSONObject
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

    @Test fun malformedStoredGrantRestrictionsCannotBecomeAutomatic() = withLocalSettings { context ->
        // Test-only plaintext box, isolated cache and preferences. No real grant or network.
        val box = object : SecretBox {
            override fun encrypt(plaintext: ByteArray, associatedData: ByteArray) = plaintext.decodeToString()
            override fun decrypt(envelope: String, associatedData: ByteArray) = envelope.encodeToByteArray()
        }
        val store = LanShareGrantStore(context, secrets = box, now = { 1_000 }, boot = { 7 })
        val prefs = context.crossProcessPreferences(LanShareGrantStore.PREFERENCES)
        val epoch = ProfileStorage.restoreEpoch(context)
        fun row() = JSONObject().put("u", "weavepeer-" + "a".repeat(32) + "-61000-1024").put("p", "A".repeat(24))
        fun load(value: JSONObject): LanShareGrant {
            assertTrue(prefs.edit().putInt("boot", 7).putString("profile", epoch)
                .putString("active", JSONArray().put(value).toString()).commit())
            return store.active().single()
        }
        val group = "a23d5214-1324-4ddc-ab12-171da23567f1"
        for (bad in listOf(17, true, "fixed", JSONArray().put("node"))) {
            assertThrows(IllegalArgumentException::class.java) { load(row().put("n", bad)) }
        }
        for (bad in listOf(17, true, JSONObject().put("id", group), JSONArray().put(group))) {
            assertThrows(IllegalArgumentException::class.java) { load(row().put("g", bad)) }
        }
        for (bad in listOf(JSONObject().put("s", 17).put("i", "node"), JSONObject().put("s", "provider"))) {
            assertThrows(IllegalArgumentException::class.java) { load(row().put("n", bad)) }
        }
        for (bad in listOf(17, true, JSONObject.NULL, JSONArray().put("192.0.2.1"))) {
            assertThrows(IllegalArgumentException::class.java) { load(row().put("hotspot", bad)) }
        }
        val implicit = load(row())
        val explicit = load(row().put("n", JSONObject.NULL).put("g", JSONObject.NULL))
        assertEquals(implicit, explicit)
        assertNull(implicit.node); assertNull(implicit.groupId); assertNull(implicit.hotspotAddress)
        val fixed = load(row().put("n", JSONObject().put("s", "provider").put("i", "node")))
        assertEquals(NodeRef("provider", "node"), fixed.node)
        assertEquals(group, load(row().put("g", group)).groupId)
        assertEquals("192.0.2.1", load(row().put("hotspot", "192.0.2.1")).hotspotAddress)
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
