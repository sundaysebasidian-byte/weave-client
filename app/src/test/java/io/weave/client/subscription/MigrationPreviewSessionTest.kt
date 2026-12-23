package io.weave.client.subscription

import io.weave.client.subscription.convert.SkipReason
import io.weave.client.subscription.convert.SkippedNode
import org.junit.Assert.*
import org.junit.Test
import kotlinx.coroutines.runBlocking

class MigrationPreviewSessionTest {
    @Test fun remotePreviewRetainsHeaderMetadataWithoutRetainingTheRawResponse() = runBlocking<Unit> {
        val session = MigrationPreviewSession()
        val metadata = SubscriptionRemoteMetadata(SubscriptionUsage(10, 20, 1000, 42), 24)
        val preview = session.prepare("fixture", "https://example.test", prepared(), metadata)
        assertEquals(metadata, session.consume(preview.token).remoteMetadata)
        assertFalse(PendingMigration::class.java.declaredFields.any { it.type == SubscriptionFetchResult::class.java })
    }

    @Test fun delayedImportCannotReplaceNewerPreviewOrResurrectDismissedCatalogue() {
        val gate = MigrationRequestGate()
        val session = ClientSourceSession()
        val old = gate.begin { session.clear() }.first
        val fresh = gate.begin { session.clear() }.first
        val record = ClientSourceRecord(ClientSourceEntry("selected", "selected"), "local://fixture") { "only selected" }
        val current = gate.publish(fresh) { session.prepare("current", listOf(record)) }
        assertThrows(java.util.concurrent.CancellationException::class.java) {
            gate.publish(old) { session.prepare("obsolete", emptyList()) }
        }
        gate.ifCurrent(old) { session.clear() }
        assertEquals(listOf(record), session.select(current.token, setOf("selected")))
        assertThrows(IllegalArgumentException::class.java) { gate.begin { session.select("stale", setOf("selected")) } }
        gate.publish(fresh) { assertEquals(listOf(record), session.select(current.token, setOf("selected"))) }
        gate.begin { session.clear() }
        assertThrows(java.util.concurrent.CancellationException::class.java) {
            gate.publish(fresh) { session.prepare("resurrected", emptyList()) }
        }
    }

    private val pipeline = SubscriptionPreparation(ClashProviderResolver(fetch = { error("Offline fixture must not fetch") }), SubscriptionPayloadParser())
    private val clash = "proxies: [{name: fixture, type: http, server: example.test, port: 8080}]\nexternal-controller: 0.0.0.0:9090\n"
    private suspend fun prepared(body: String = clash) = pipeline.prepare(body, "local://fixture")

    @Test fun `preview recognizes each actual source format and normalized protocol`() = runBlocking<Unit> {
        val samples = listOf(
            clash to SubscriptionFormat.CLASH_YAML,
            "socks5://example.test:1080#fixture" to SubscriptionFormat.URI_LIST,
            """{"outbounds":[{"type":"socks","tag":"fixture","server":"example.test","server_port":1080}]}""" to SubscriptionFormat.SING_BOX_JSON,
            """{"outbounds":[{"protocol":"socks","tag":"fixture","settings":{"servers":[{"address":"example.test","port":1080}]}}]}""" to SubscriptionFormat.V2RAY_JSON,
        )
        for ((body, format) in samples) {
            val value = MigrationPreviewSession().prepare("fixture", "local://fixture", prepared(body))
            assertEquals(format, value.format)
            assertEquals(1, value.counts.imported)
            assertTrue(value.protocols.isNotEmpty())
            assertFalse(value.remote)
        }
    }

    @Test fun `metadata excludes credentials and runtime control settings`() = runBlocking<Unit> {
        val prepared = prepared("proxies: [{name: fixture, type: http, server: example.test, port: 8080, password: secret-fixture}]\nexternal-controller: 0.0.0.0:9090")
        val session = MigrationPreviewSession()
        val preview = session.prepare("fixture", "https://example.test/?token=private-fixture", prepared)
        assertTrue(preview.remote)
        assertFalse(preview.toString().contains("secret-fixture"))
        assertFalse(preview.toString().contains("private-fixture"))
        assertFalse(prepared.first.contains("external-controller"))
        assertTrue(session.consume(preview.token).prepared.first.contains("secret-fixture"))
    }

    @Test fun `confirmation uses exact reviewed payload and cannot replay`() = runBlocking<Unit> {
        val session = MigrationPreviewSession()
        val prepared = prepared()
        val preview = session.prepare("fixture", "local://fixture", prepared)
        assertSame(prepared, session.consume(preview.token).prepared)
        assertThrowsSuspending(IllegalArgumentException::class.java) { session.consume(preview.token) }
    }

    @Test fun `expired previews cannot be confirmed`() = runBlocking<Unit> {
        var nanos = 0L
        val session = MigrationPreviewSession { nanos }
        val preview = session.prepare("fixture", "local://fixture", prepared())
        nanos = 300_000_000_000L
        assertThrowsSuspending(IllegalArgumentException::class.java) { session.consume(preview.token) }
    }

    @Test fun `cancel and replacement invalidate previous token`() = runBlocking<Unit> {
        val session = MigrationPreviewSession()
        val old = session.prepare("old", "local://fixture", prepared())
        val new = session.prepare("new", "local://fixture", prepared())
        assertThrowsSuspending(IllegalArgumentException::class.java) { session.consume(old.token) }
        assertEquals("new", session.consume(new.token).preview.name)
        val cancelled = session.prepare("cancelled", "local://fixture", prepared())
        session.clear()
        assertThrowsSuspending(IllegalArgumentException::class.java) { session.consume(cancelled.token) }
    }

    @Test fun `invalid files fail actual pipeline before a usable preview exists`() = runBlocking<Unit> {
        for (body in listOf("<!doctype html><html>login required</html>", "{\"profiles\":[]}", "proxies: []", "invalid base64!")) {
            assertTrue("Input must not yield a usable preview", runCatching {
                MigrationPreviewSession().prepare("fixture", "local://fixture", prepared(body))
            }.isFailure)
        }
    }

    @Test fun `mixed unsupported links are counted rather than silently dropped`() = runBlocking<Unit> {
        val result = prepared("socks5://example.test:1080#fixture\nunsupported://example.test:443#lost")
        assertEquals(listOf("fixture"), result.second.nodes.map { it.name })
        assertEquals(listOf(SkippedNode("lost", SkipReason.PROTOCOL)), result.skipped)
        assertEquals(mapOf(SkipReason.PROTOCOL to 1), result.counts.skipped)
        assertThrowsSuspending(SubscriptionImportException::class.java) { prepared("unsupported://example.test:443#lost") }
    }

    @Test fun `standard sing box shadowsocks alias converts and is counted exactly`() = runBlocking<Unit> {
        val body = """{"outbounds":[{"type":"shadowsocks","tag":"fixture","server":"example.test","server_port":443,"method":"aes-128-gcm","password":"synthetic-secret"}]}"""
        val result = prepared(body)
        assertEquals(SubscriptionFormat.SING_BOX_JSON, result.inputFormat)
        assertEquals(1, result.counts.imported)
        val node = ClashYamlCodec.nodes(ClashYamlCodec.read(result.first)).single()
        assertEquals("ss", node["type"])
        assertEquals("synthetic-secret", node["password"])
    }

    @Test fun `sing box socks authentication survives actual mapping`() = runBlocking<Unit> {
        val body = """{"outbounds":[{"type":"socks","tag":"fixture","server":"example.test","server_port":1080,"username":"synthetic-user","password":"synthetic-secret"}]}"""
        val node = ClashYamlCodec.nodes(ClashYamlCodec.read(prepared(body).first)).single()
        assertEquals("socks5", node["type"])
        assertEquals("synthetic-user", node["username"])
        assertEquals("synthetic-secret", node["password"])
    }

    @Test fun `unmapped transport and missing credentials fail before normalization succeeds`() = runBlocking<Unit> {
        val outbound = """{"outbounds":[{"type":"vless","tag":"fixture","server":"example.test","server_port":443,"uuid":"00000000-0000-0000-0000-000000000001","transport":{"type":"quic"}}]}"""
        assertThrowsSuspending(SubscriptionImportException::class.java) { prepared(outbound) }
        assertThrowsSuspending(SubscriptionImportException::class.java) { prepared(outbound.replace("\"uuid\":\"00000000-0000-0000-0000-000000000001\",", "")) }
    }
    @Test fun `standard v2ray trojan server password is preserved`() = runBlocking<Unit> {
        val body = """{"outbounds":[{"protocol":"trojan","tag":"fixture","settings":{"servers":[{"address":"example.test","port":443,"password":"synthetic-secret"}]},"streamSettings":{"network":"tcp","security":"tls","tlsSettings":{"serverName":"example.test"}}}]}"""
        val node = ClashYamlCodec.nodes(ClashYamlCodec.read(prepared(body).first)).single()
        assertEquals("trojan", node["type"])
        assertEquals("synthetic-secret", node["password"])
        assertEquals("example.test", node["sni"])
    }

    @Test fun `v2ray multiple servers and users each become a node`() = runBlocking<Unit> {
        val server = """{"address":"example.test","port":1080}"""
        val multipleServers = """{"outbounds":[{"protocol":"socks","settings":{"servers":[$server,$server]}}]}"""
        val multipleUsers = """{"outbounds":[{"protocol":"socks","settings":{"servers":[{"address":"example.test","port":1080,"users":[{"user":"one","pass":"one"},{"user":"two","pass":"two"}]}]}}]}"""
        for (body in listOf(multipleServers, multipleUsers)) {
            assertEquals(listOf("socks 节点 1 1", "socks 节点 1 2"), prepared(body).second.nodes.map { it.name })
        }
        assertEquals(listOf("one", "two"), ClashYamlCodec.nodes(ClashYamlCodec.read(prepared(multipleUsers).first)).map { it["username"] })
    }

    @Test fun `unmapped v2ray transports fail before preview can be saved`() = runBlocking<Unit> {
        for (transport in listOf("httpupgrade", "xhttp", "kcp", "quic", "http")) {
            val body = """{"outbounds":[{"protocol":"socks","settings":{"servers":[{"address":"example.test","port":1080}]},"streamSettings":{"network":"$transport"}}]}"""
            assertThrowsSuspending(SubscriptionImportException::class.java) { prepared(body) }
        }
    }

    @Test fun `v2ray reality identity uses its actual settings`() = runBlocking<Unit> {
        val body = """{"outbounds":[{"protocol":"vless","tag":"fixture","settings":{"vnext":[{"address":"example.test","port":443,"users":[{"id":"00000000-0000-0000-0000-000000000001"}]}]},"streamSettings":{"network":"tcp","security":"reality","realitySettings":{"serverName":"public.example.test","fingerprint":"chrome","publicKey":"synthetic-public-key","shortId":"00"}}}]}"""
        val node = ClashYamlCodec.nodes(ClashYamlCodec.read(prepared(body).first)).single()
        assertEquals("public.example.test", node["servername"])
        assertEquals("chrome", node["client-fingerprint"])
    }


    @Test fun reviewedLocalPayloadSurvivesLateOldCompletionOnlyUnderTheCurrentToken() = runBlocking<Unit> {
        val checked = listOf(prepared(), prepared(clash.replace("name: fixture", "name: second fixture")))
        for (seed in 0 until 72) {
            var nanos = 0L
            val session = MigrationPreviewSession { nanos }
            val gate = MigrationRequestGate()
            val previousTicket = gate.begin(session::clear).first
            val previous = gate.publish(previousTicket) {
                session.prepare("Same document name", "local://fixture", checked[seed % 2])
            }
            val ticket = gate.begin(session::clear).first
            val selected = checked[1 - seed % 2]
            val current = gate.publish(ticket) {
                session.prepare("Same document name", "local://fixture", selected)
            }
            if (seed % 2 == 0) {
                assertThrows(java.util.concurrent.CancellationException::class.java) {
                    gate.publish(previousTicket) { error("Retired async completion reached publication") }
                }
            } else gate.ifCurrent(previousTicket) { error("Retired save reached current preview") }
            assertThrows(IllegalArgumentException::class.java) { session.consume(previous.token) }
            // Close to expiry and after expiry must be distinct. Prepare the same data each time.
            nanos = 300_000_000_000L + seed % 3 - 1
            if (nanos < 300_000_000_000L) {
                val reviewed = session.consume(current.token)
                assertSame(selected, reviewed.prepared)
                assertEquals(current.counts, reviewed.prepared.counts)
                assertEquals(current.protocols, reviewed.prepared.second.protocols)
            }
            assertThrows(IllegalArgumentException::class.java) { session.consume(current.token) }
        }
    }
}
