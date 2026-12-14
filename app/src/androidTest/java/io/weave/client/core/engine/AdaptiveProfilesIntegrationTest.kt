package io.weave.client.core.engine

import android.content.Context
import android.content.ContextWrapper
import android.content.pm.ApplicationInfo
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.weave.client.BuildConfig
import io.weave.client.core.bridge.NativeBridge
import io.weave.client.data.NetworkProfileStore
import io.weave.client.domain.*
import io.weave.client.routing.*
import io.weave.client.subscription.*
import io.weave.client.transfer.*
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AdaptiveProfilesIntegrationTest {
    @Test fun davListRemainsInDirectoryAndRejectsDocumentDeclarations() = runBlocking {
        val folder = DavFolder("https://example.org/snapshots/", "", "")
        val version = DavFolder.nextVersion()
        var body = """
            <d:multistatus xmlns:d="DAV:">
              <d:response><d:href>/snapshots/$version</d:href></d:response>
              <d:response><d:href>/different/${DavFolder.nextVersion()}</d:href></d:response>
              <d:response><d:href>https://outside.example/snapshots/${DavFolder.nextVersion()}</d:href></d:response>
            </d:multistatus>
        """.trimIndent()
        val mock = OkHttpClient.Builder().addInterceptor { chain ->
            val req = chain.request()
            assertEquals("PROPFIND", req.method)
            assertEquals("1", req.header("Depth"))
            Response.Builder().request(req).protocol(Protocol.HTTP_1_1).message("fixture").code(207)
                .body(body.toResponseBody()).build()
        }.build()
        val dav = WebDavSnapshots({ error("Offline") }, mock)
        assertEquals(listOf(version), dav.list(folder))
        body = "<!DOCTYPE example>$body"
        assertTrue(runCatching { dav.list(folder) }.isFailure)
    }

    @Test fun encryptedEditorOverlayAndMihomoAgree(): Unit = runBlocking {
        val base = InstrumentationRegistry.getInstrumentation().targetContext
        check(BuildConfig.DEBUG && base.packageName.endsWith(".acceptance"))
        val root = Files.createTempDirectory(base.cacheDir.toPath(), "adaptive-").toFile()
        val app = object : ContextWrapper(base) {
            override fun getApplicationContext(): Context = this
            override fun getNoBackupFilesDir(): File = root
            override fun getCacheDir(): File = File(root, "cache").apply { mkdirs() }
            override fun getApplicationInfo() = ApplicationInfo(base.applicationInfo).apply { dataDir = root.absolutePath }
            override fun getSharedPreferences(name: String?, mode: Int) = base.getSharedPreferences("adaptive-qa-$name", mode)
        }
        try {
            val repository = SubscriptionRepository(app)
            val assembler = MihomoConfigAssembler(app)
            NativeBridge.initialize(app).getOrThrow()
            val engine = MihomoEngineAdapter(app)
            for (p in ManualProtocol.entries.filter { it != ManualProtocol.SOCKS }) {
                val draft = ManualProxyDraft(p, p.type, "example.org", "443", if (p.usesUser) "fixture" else "",
                    if (p.usesId) "aaaaaaaa-aaaa-4aaa-abaa-aaaaaaaaaaaa" else "fixture-only",
                    p.requiresTls || p.usesId, "", "aes-256-gcm",
                    transport = when (p) {
                        ManualProtocol.VMESS -> "ws"
                        ManualProtocol.VLESS -> "grpc"
                        else -> "tcp"
                    },
                    transportPath = if (p.usesId) "/echo" else "",
                    wsHost = if (p == ManualProtocol.VMESS) "example.org" else "",
                    udp = if (p.usesId) true else null)
                val saved = repository.createManualSocks(draft)
                val id = repository.loadNodes(saved.id).single().id
                val original = repository.loadManualSocks(saved.id)
                assertEquals(p, original.node.protocol)
                assertEquals(p, repository.copyNode(saved.id, id).node.protocol)
                val changed = ManualProxyDraft(p, draft.name, draft.host, "8443", draft.user, draft.password,
                    draft.tls, draft.sni, draft.cipher, draft.transport, draft.transportPath, draft.wsHost, draft.udp)
                repository.editManualSocks(saved.id, original, changed)
                assertEquals(id, repository.loadNodes(saved.id).single().id)
                assertTrue(runCatching { repository.editManualSocks(saved.id, original, draft) }.isFailure)
                val target = RouteTarget(RouteKind.FIXED, "fixture", saved.id, id)
                val yaml = assembler.assemble(emptyList(), RoutingMode.GLOBAL, target).yaml
                assertTrue(p.type, engine.validate(yaml).isSuccess)
            }
            val remote = repository.importText("fixture", "proxies: [{name: primary, type: http, server: example.org, port: 8080}]")
            val store = ClashOverlayStore(app, repository)
            val source = """
                proxy-groups:
                  - {name: Group, type: select, proxies: [Pool]}
                  - {name: Pool, type: url-test, proxies: [primary]}
                rules:
                  - DOMAIN-SUFFIX,example.org,Group
                  - IP-CIDR,192.0.2.0/24,DIRECT,no-resolve
                  - NETWORK,UDP,Pool
                  - DST-PORT,443,Group
                dns:
                  fake-ip-filter: ['+.internal.example']
            """.trimIndent()
            val preview = store.preview(source)
            assertEquals(0, preview.additions.omitted)
            val receipt = store.apply(preview, ClashRouteOverlay.Selection())
            assertTrue(runCatching { store.apply(preview, ClashRouteOverlay.Selection()) }.isFailure)
            val data = NetworkProfileStore(app)
            val saved = data.read()
            val group = preview.additions.groups.first().id
            val rule = AppDomainRule("org.sample", "example.org", DestinationAction.GROUP, group = group)
            val next = saved.profiles.copy(appRules = listOf(rule), dns = listOf(DnsOverride("example.org", DnsProfile.ALI_DNS, true)))
            val target = RouteTarget(RouteKind.AUTO, "fixture", remote.id)
            val yaml = assembler.assemble(emptyList(), RoutingMode.RULE, target, mapOf("org.sample" to 12345),
                NetworkPreferences(fakeIp = true), profile = next.resolve(LinkClass.WIFI, 100, 12)).yaml
            assertTrue(yaml.contains("AND,((UID,12345),(DOMAIN-SUFFIX,example.org)),group.$group"))
            assertTrue(yaml.contains("+.example.org"))
            engine.validate(yaml).getOrThrow()
            store.undo(receipt)
            assertTrue(CustomProxyGroupStore(app).list().isEmpty())
            assertTrue(LocalRouteRuleStore(app).list().isEmpty())
            assertTrue(data.read().profiles.dns.isEmpty())
            assertTrue(runCatching { data.save(saved, next) }.isFailure)
            val profile = next.copy(appRules = listOf(rule.copy(action = DestinationAction.REJECT, group = null)))
            data.save(data.read(), profile)
            val local = LocalRouteRuleStore(app)
            val previousRules = listOf(LocalRouteRule(type = LocalRuleType.DOMAIN, value = "test.example", action = LocalRuleAction.REJECT))
            local.save(previousRules)
            val vault = WeaveBackup(app, repository)
            val first = vault.changedSnapshot("fixture-only".toCharArray(), null)
            val encrypted = requireNotNull(first.second)
            val entries = BackupCodec.decrypt(encrypted, "fixture-only".toCharArray())
            assertNull(vault.changedSnapshot("fixture-only".toCharArray(), first.first).second)
            val conflict = previousRules.single().copy(action = LocalRuleAction.DIRECT)
            val extra = LocalRouteRule(type = LocalRuleType.DOMAIN, value = "new.example", action = LocalRuleAction.REJECT)
            local.save(listOf(conflict, extra))
            val restore = vault.prepareRestore(entries)
            assertEquals(1, restore.preview.routingConflicts)
            vault.restore(restore, WeaveBackup.Scope.MERGE_LOCAL)
            assertEquals(listOf(conflict, extra), local.list())
            vault.restore(vault.prepareRestore(entries), WeaveBackup.Scope.MERGE_BACKUP)
            assertEquals(previousRules + extra, local.list())
            if (InstrumentationRegistry.getArguments().getString("weaveDavFixture") == "true") {
                check(android.os.Build.MODEL.contains("sdk") && base.packageName == "io.weave.client.next.acceptance")
                checkDavRoundTrip(app, vault, encrypted)
            }
            val device = NetworkProfiles(tolerance = 123)
            data.save(data.read(), device)
            local.save(emptyList())
            vault.restore(vault.prepareRestore(entries), WeaveBackup.Scope.LOCAL_RULES)
            assertEquals(previousRules, local.list())
            assertEquals(device, data.read().profiles)
            vault.restore(entries)
            assertEquals(profile, data.read().profiles)
        } finally {
            root.deleteRecursively()
        }
    }

    private suspend fun checkDavRoundTrip(app: Context, vault: WeaveBackup, encrypted: ByteArray) {
        val version = DavFolder.nextVersion()
        val uploaded = mutableListOf<ByteArray>()
        val mock = OkHttpClient.Builder().addInterceptor { chain ->
            val req = chain.request()
            val (code, body) = when (req.method) {
                "PROPFIND" -> 207 to ("<d:multistatus xmlns:d=\"DAV:\"><d:response>" +
                    "<d:href>/vault/$version</d:href></d:response></d:multistatus>").toResponseBody()
                "GET" -> 200 to encrypted.toResponseBody()
                "PUT" -> {
                    assertEquals("*", req.header("If-None-Match"))
                    val payload = okio.Buffer()
                    requireNotNull(req.body).writeTo(payload)
                    uploaded += payload.readByteArray()
                    201 to "".toResponseBody()
                }
                else -> error(req.method)
            }
            Response.Builder().request(req).protocol(Protocol.HTTP_1_1).message("fixture").code(code).body(body).build()
        }.build()
        val dav = WebDavSnapshots({ error("Offline") }, mock)
        val sync = DavSync(app)
        try {
            sync.enable("https://example.org/vault/", "tester", "fixture-login", "fixture-only")
            sync.run(dav, vault)
            sync.run(dav, vault)
            assertEquals(version, sync.status().pending)
            assertArrayEquals(encrypted, sync.incoming(version))
            vault.preview(BackupCodec.decrypt(uploaded.single(), "fixture-only".toCharArray()))
        } finally {
            sync.disable()
        }
        assertFalse(sync.status().enabled)
        assertTrue(runCatching { sync.incoming(version) }.isFailure)
    }
}
