package io.weave.client.core.vpn

import androidx.test.platform.app.InstrumentationRegistry
import io.weave.client.core.share.ConfiguredGrant
import io.weave.client.BuildConfig
import io.weave.client.core.engine.MihomoConfigAssembler
import io.weave.client.core.engine.MihomoEngineAdapter
import io.weave.client.data.LanShareGrantStore
import io.weave.client.domain.NetworkPreferences
import io.weave.client.domain.RoutingMode
import io.weave.client.subscription.ClashYamlCodec
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class HotspotScopedGrantsTest {
    @Test fun onlyEndpointSpecificGuestsMayUseThePersonalHotspot() = runBlocking {
        val isolated = InstrumentationRegistry.getArguments().getString("isolatedRoutingTest") == "true"
        check(BuildConfig.DEBUG && (isolated || BuildConfig.APPLICATION_ID.endsWith(".acceptance")))
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        val store = LanShareGrantStore(app)
        val fixture = "192.168.173.1"
        val peers = mutableListOf<String>()
        try {
            val first = store.create(null, 120_000, 256 * 1024, label = "tablet", hotspotAddress = fixture).also { peers.add(it.user) }
            val second = store.create(null, 120_000, 256 * 1024, label = "laptop", hotspotAddress = fixture).also { peers.add(it.user) }
            store.create(null, 120_000, 256 * 1024).also { peers.add(it.user) }
            val assembler = MihomoConfigAssembler(app)
            suspend fun config(addresses: List<String>?, hotspot: Boolean): Map<String, Any?> {
                val built = assembler.assemble(emptyList(), RoutingMode.DIRECT,
                    networkPreferences = NetworkPreferences(lanSharing = true), trustedShareAddresses = addresses, hotspotOnlyShare = hotspot)
                val expected = if (hotspot && fixture in addresses.orEmpty()) store.active().filter { it.hotspotAddress == fixture }
                    .mapTo(mutableSetOf()) { ConfiguredGrant.receipt(fixture, it.user, it.password) } else emptySet()
                if (hotspot) assertEquals(expected, built.configuredGrantReceipts)
                MihomoEngineAdapter(app).validate(built.yaml).getOrThrow()
                val parsed = ClashYamlCodec.read(built.yaml)
                val listeners = parsed["listeners"] as? List<*> ?: emptyList<Any?>()
                val actual = listeners.filterIsInstance<Map<*, *>>()
                    .filter { (it["port"] as? Number)?.toInt() == LanShareGrantStore.PORT }
                    .flatMap { (it["users"] as? List<*>).orEmpty() }.filterIsInstance<Map<*, *>>()
                    .mapTo(mutableSetOf()) { it["username"] as String }
                assertEquals(actual, built.installedShareGrantUsers)
                return parsed
            }
            val live = config(listOf(fixture), true)
            assertEquals(false, live["allow-lan"])
            assertEquals("127.0.0.1", live["bind-address"])
            val listener = (live["listeners"] as List<*>).single() as Map<*,*>
            assertEquals(7891, (listener["port"] as Number).toInt())
            assertEquals(fixture, listener["listen"])
            assertEquals(setOf(first.user, second.user), (listener["users"] as List<*>).map { (it as Map<*,*>)["username"] }.toSet())
            assertFalse("listeners" in config(emptyList(), true))
            assertFalse("listeners" in config(null, true))
            assertFalse("listeners" in config(listOf("192.168.173.2"), true))
            assertFalse(config(listOf(fixture), false).toString().contains(first.user))
            store.remove(first.user)
            val after = config(listOf(fixture), true)
            assertFalse(after.toString().contains(first.user))
            assertTrue(after.toString().contains(second.user))
        } finally { peers.forEach(store::remove) }
    }
}
