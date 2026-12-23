package io.weave.client.core.engine

import android.content.Context
import android.content.ContextWrapper
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.weave.client.core.diagnostics.DirectExposure
import io.weave.client.core.vpn.RuntimeFailure
import io.weave.client.data.RuntimeSettingsStore
import io.weave.client.domain.*
import io.weave.client.subscription.SubscriptionPayloadParser
import io.weave.client.subscription.SubscriptionSecretStore
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith

/** No remote credentials or servers: validate the real native parser across saved UI settings. */
@RunWith(AndroidJUnit4::class)
class MihomoStartupConfigurationTest {
    @Test fun hysteria2AndSavedSettingsProduceValidNativeProfiles() = runBlocking {
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        val root = Files.createTempDirectory(app.cacheDir.toPath(), "startup-matrix-").toFile()
        val context = isolated(app, root)
        val store = SubscriptionSecretStore(context)
        val engine = MihomoEngineAdapter(context)
        try {
            val payload = """
                proxies:
                  - name: DMIT-LAX-HY2-fixture
                    type: hysteria2
                    server: 127.0.0.1
                    port: 443
                    password: 'not-a-real-credential'
                    sni: example.com
                    skip-cert-verify: false
                    up: 100
                    down: 100
            """.trimIndent()
            val record = store.save("fixture", "inline://fixture", payload, SubscriptionPayloadParser().parse(payload))
            val fixed = RouteTarget(RouteKind.FIXED, "fixture", record.id, record.nodes.single().id)
            val automatic = RouteTarget(RouteKind.AUTO, "auto", record.id)
            val baseline = NetworkPreferences()
            // A preset transport is saved separately from the scheme of a custom endpoint.
            val settingsStore = RuntimeSettingsStore(context)
            assertEquals(listOf(DnsTransport.DOH, DnsTransport.DOT), DnsTransport.presets)
            assertThrows(IllegalArgumentException::class.java) { settingsStore.setDnsTransport(DnsTransport.DOQ) }
            val presetProfiles = DnsProfile.entries.filterNot { it == DnsProfile.CUSTOM }
            val preferences = buildList {
                presetProfiles.forEach { profile ->
                    DnsTransport.presets.forEach { transport ->
                        add(baseline.copy(dnsProfile = profile, dnsTransport = transport,
                            customDnsEndpoint = "https://dns.example.com/dns-query"))
                    }
                }
                // A custom endpoint controls the transport even with a stale preset value.
                val endpoints = listOf("https://dns.example.com/dns-query", "tls://dns.example.com", "quic://dns.example.com")
                for (transport in DnsTransport.entries) {
                    for (endpoint in endpoints) {
                        add(baseline.copy(dnsProfile = DnsProfile.CUSTOM, dnsTransport = transport,
                            customDnsEndpoint = endpoint))
                    }
                }
                AutomaticStrategy.entries.forEach { add(baseline.copy(automaticStrategy = it)) }
                DnsRoutingMode.entries.forEach { add(baseline.copy(dnsRoutingMode = it)) }
                Ipv6Mode.entries.forEach { add(baseline.copy(ipv6Mode = it)) }
                add(baseline.copy(strategyScope = StrategyScope.CROSS_SUBSCRIPTION))
                add(baseline.copy(domesticDirect = false, blockUdpStun = true))
            }.distinct()
            // Keep every unsupported preset combination as an explicit rejection check.
            for (profile in presetProfiles) {
                for (mode in RoutingMode.entries) {
                    for (target in listOf(fixed, automatic)) {
                        val error = assertThrows(IllegalStateException::class.java) {
                            MihomoConfigAssembler(context, store).assemble(emptyList(), mode, target,
                                networkPreferences = baseline.copy(dnsProfile = profile, dnsTransport = DnsTransport.DOQ))
                        }
                        assertEquals("Preset DNS configuration requires DoH or DoT", error.message)
                    }
                }
            }
            val failures = mutableListOf<String>()
            for ((index, settings) in preferences.withIndex()) {
                for (mode in RoutingMode.entries) {
                    for (target in listOf(fixed, automatic)) {
                        val result = runCatching {
                            val assembled = MihomoConfigAssembler(context, store).assemble(
                                routes = listOf(AppRoute("com.example.browser", "Fixture browser", "F", fixed, 0L)),
                                mode = mode,
                                defaultTarget = target,
                                packageUids = mapOf("com.example.browser" to 10123),
                                networkPreferences = settings,
                            )
                            engine.validate(assembled.yaml).getOrThrow()
                            assertEquals(settings.dnsProfile, assembled.privacy.dnsProfile)
                            assertEquals(settings.effectiveDnsTransport, assembled.privacy.dnsTransport)
                            assertEquals(settings.bootstrapDns.encrypted, assembled.privacy.encryptedBootstrap)
                            assertEquals(settings.blockUdpStun, assembled.privacy.blockUdpStun)
                            assertEquals(settings.ipv6Mode, assembled.privacy.ipv6Mode)
                            assertEquals(when (mode) {
                                RoutingMode.DIRECT -> DirectExposure.ALL
                                RoutingMode.GLOBAL -> DirectExposure.GLOBAL
                                RoutingMode.RULE -> if (settings.domesticDirect) DirectExposure.DOMESTIC else DirectExposure.UNCONFIRMED
                            }, assembled.privacy.direct)
                            if (settings.dnsProfile == DnsProfile.CUSTOM) {
                                assertTrue(assembled.yaml.contains(settings.customDnsEndpoint))
                            }
                            if (mode == RoutingMode.DIRECT) {
                                assertEquals("Direct mode must not load subscriptions", 0, assembled.usableSubscriptions)
                                assertTrue(assembled.requiredNodeGroups.isEmpty())
                            }
                            if (settings.strategyScope == StrategyScope.CROSS_SUBSCRIPTION &&
                                mode != RoutingMode.DIRECT && target.kind == RouteKind.FIXED
                            ) {
                                assertTrue("Fixed exits do not start an automatic group",
                                    "WEAVE-CROSS-AUTO" !in assembled.requiredNodeGroups)
                            }
                        }
                        if (result.isFailure) failures += "case=$index mode=$mode target=${target.kind}: " +
                            result.exceptionOrNull().toString()
                    }
                }
            }
            assertTrue(failures.joinToString("\n"), failures.isEmpty())
            val stale = AppRoute("com.example.unavailable", "Unavailable", "U",
                RouteTarget(RouteKind.FIXED, "Deleted", record.id, "unknown"), 0L)
            val stillUsable = MihomoConfigAssembler(context, store).assemble(
                routes = listOf(stale), mode = RoutingMode.RULE, defaultTarget = fixed,
                packageUids = mapOf(stale.packageName to 10124),
            )
            engine.validate(stillUsable.yaml).getOrThrow()
            assertTrue(stillUsable.yaml.contains("UID,10124,REJECT"))
            assertTrue(runCatching {
                MihomoConfigAssembler(context, store).assemble(emptyList(), RoutingMode.RULE, stale.target)
            }.isFailure)
        } finally {
            engine.stop()
            store.list().forEach { store.delete(it.id) }
            root.deleteRecursively()
        }
    }

    /** The core loads all nodes or none, so the ones it refuses have to be found and left out. */
    @Test fun nodesTheCoreRefusesDoNotPreventTheConnection() = runBlocking {
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        val root = Files.createTempDirectory(app.cacheDir.toPath(), "refused-nodes-").toFile()
        val context = isolated(app, root)
        val store = SubscriptionSecretStore(context)
        val engine = MihomoEngineAdapter(context)
        try {
            val payload = """
                proxies:
                  - {name: good, type: ss, server: 127.0.0.1, port: 1, cipher: aes-128-gcm, password: fixture}
                  - {name: bad cipher, type: ss, server: 127.0.0.1, port: 1, cipher: unknown, password: fixture}
                  - {name: chained, type: socks5, server: 127.0.0.1, port: 1, dialer-proxy: good}
                  - {name: new protocol, type: future, server: 127.0.0.1, port: 1}
            """.trimIndent()
            val record = store.save("fixture", "inline://fixture", payload, SubscriptionPayloadParser().parse(payload))
            fun fixed(name: String) = RouteTarget(RouteKind.FIXED, name, record.id, record.nodes.single { it.name == name }.id)
            val automatic = RouteTarget(RouteKind.AUTO, "auto", record.id)
            val routes = listOf(
                AppRoute("com.example.good", "Good", "G", fixed("chained"), 0L),
                AppRoute("com.example.bad", "Bad", "B", fixed("bad cipher"), 0L),
            )
            val assembler = MihomoConfigAssembler(context, store)
            fun assemble(target: RouteTarget) = assembler.assemble(routes, RoutingMode.RULE, target,
                packageUids = mapOf("com.example.good" to 10123, "com.example.bad" to 10124))

            val refused = assemble(automatic)
            assertTrue(engine.validate(refused.yaml).isFailure)
            assertTrue(assembler.excludeRefusedNodes(refused, engine::validate))
            val usable = assemble(automatic)
            engine.validate(usable.yaml).getOrThrow()
            assertEquals(listOf("bad cipher", "new protocol"), usable.refusedNodes)
            assertTrue(usable.yaml.contains("UID,10124,REJECT"))
            assertTrue(!usable.yaml.contains("UID,10123,REJECT"))
            assertTrue("Nothing is left to exclude", !assembler.excludeRefusedNodes(usable, engine::validate))
            val failure = runCatching { assemble(fixed("bad cipher")) }.exceptionOrNull()
            assertEquals(RuntimeFailure.NODE_CONFIGURATION, RuntimeFailure.of(failure))
        } finally {
            engine.stop()
            store.list().forEach { store.delete(it.id) }
            root.deleteRecursively()
        }
    }

    private fun isolated(app: Context, root: File): Context = object : ContextWrapper(app) {
        override fun getApplicationContext(): Context = this
        override fun getCacheDir() = File(root, "cache").apply { mkdirs() }
        override fun getNoBackupFilesDir() = File(root, "private").apply { mkdirs() }
        override fun getApplicationInfo() = android.content.pm.ApplicationInfo(app.applicationInfo).apply { dataDir = root.absolutePath }
        override fun getSharedPreferences(name: String, mode: Int) =
            app.getSharedPreferences(root.name + name, mode)
    }
}
