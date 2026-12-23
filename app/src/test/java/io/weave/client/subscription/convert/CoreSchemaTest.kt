package io.weave.client.subscription.convert

import io.weave.client.subscription.BoundedJsonReader
import io.weave.client.subscription.SubscriptionPayloadParser
import java.io.File
import java.util.Properties
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The core ignores options it does not know, so a wrong key is not an error but a node that does
 * something else. `core-schema.json` lists what the pinned core really reads; regenerate it with
 * `tools/core-compat` when the core changes.
 */
class CoreSchemaTest {
    private val schema = BoundedJsonReader.parseObject(
        checkNotNull(javaClass.classLoader!!.getResourceAsStream("core-schema.json")).use { it.readBytes().decodeToString() },
    )
    private fun type(name: String) = schema.obj("types")!!.obj(name)
    private fun options(name: String) = type(name)!!.obj("options")!!

    @Test fun schemaBelongsToTheBundledCore() {
        val file = listOf(File("core-lock.properties"), File("../core-lock.properties")).first(File::isFile)
        val lock = Properties().apply { file.reader().use(::load) }
        assertEquals(lock.getProperty("mihomo.version"), schema["version"])
        val module = File(file.absoluteFile.parentFile, "tools/core-compat/go.mod").readText()
        assertTrue("tools/core-compat/go.mod", "github.com/metacubex/mihomo ${schema["version"]}\n" in module)
    }

    @Test fun everyWrittenOptionExistsInTheCore() {
        val problems = ArrayList<String>()
        fun compare(path: String, value: Map<*, *>, known: Map<String, Any?>) {
            for ((key, child) in value) {
                val expected = known[key]
                if (expected == null) problems += "$path.$key"
                else if (child is Map<*, *> && expected is Map<*, *>) compare("$path.$key", child, known.obj(key as String)!!)
            }
        }
        for (case in SubscriptionCorpus.all) {
            val node = SubscriptionPayloadParser().runtimeNodes(case.input).single()
            compare(case.title, node - "type", options(node["type"] as String))
            (node["plugin-opts"] as? Map<*, *>)?.let { options ->
                compare("${case.title}.plugin-opts", options, schema.obj("plugins")!!.obj(node["plugin"] as String)!!)
            }
        }
        assertTrue(problems.joinToString("\n"), problems.isEmpty())
    }

    @Test fun protocolTableMatchesTheCore() {
        for (protocol in CoreProtocol.entries) {
            val options = checkNotNull(type(protocol.type)) { "${protocol.type} is gone" }.obj("options")!!
            protocol.serverNameKey?.let { assertTrue("${protocol.type} $it", it in options) }
            if (protocol.optionalTls) assertTrue(protocol.type, "tls" in options)
            if (protocol.udpSwitch) assertTrue(protocol.type, "udp" in options)
            assertEquals(protocol.type, "reality-opts" in options, protocol.reality)
            assertEquals(protocol.type, "client-fingerprint" in options, protocol.clientFingerprint || protocol == CoreProtocol.SNELL)

            val networks = type(protocol.type)!!.strings("networks").toSet()
            val names = mapOf(
                Transport.Kind.HTTP to "http", Transport.Kind.H2 to "h2", Transport.Kind.WEBSOCKET to "ws",
                Transport.Kind.HTTP_UPGRADE to "ws", Transport.Kind.GRPC to "grpc", Transport.Kind.XHTTP to "xhttp",
                Transport.Kind.KCP to "kcp",
            )
            for ((kind, network) in names) {
                assertEquals("${protocol.type} over $network", network in networks, kind in protocol.transports)
            }
        }
        // Everything the core can do must be reachable: a new type or transport shows up here.
        val written = CoreProtocol.entries.map(CoreProtocol::type).toSet()
        val nativeOnly = setOf(
            "direct", "dns", "reject", "rematch", "gost-relay", "masque", "openvpn", "shadowquic", "sudoku", "tailscale", "trusttunnel",
            "easytier", "zerotier",
        )
        assertEquals(schema.obj("types")!!.keys, written + nativeOnly)
    }

    @Test fun providerOverridesMatchTheCore() {
        val handled = ProviderRules.VALUE_OVERRIDES + setOf("additional-prefix", "additional-suffix", "proxy-name", "override-expr")
        assertEquals(schema.obj("provider-override")!!.keys, handled)
    }
}
