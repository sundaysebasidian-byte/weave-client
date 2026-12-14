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
                    p.requiresTls || p.usesId, "", "aes-256-gcm")
                val saved = repository.createManualSocks(draft)
                val id = repository.loadNodes(saved.id).single().id
                val original = repository.loadManualSocks(saved.id)
                assertEquals(p, original.node.protocol)
                assertEquals(p, repository.copyNode(saved.id, id).node.protocol)
                val changed = ManualProxyDraft(p, draft.name, draft.host, "8443", draft.user, draft.password,
                    draft.tls, draft.sni, draft.cipher)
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
                  - {name: Group, type: select, proxies: [primary]}
                rules:
                  - DOMAIN-SUFFIX,example.org,Group
                dns:
                  fake-ip-filter: ['+.internal.example']
            """.trimIndent()
            val preview = store.preview(source)
            assertEquals(0, preview.additions.omitted)
            val receipt = store.apply(preview, ClashRouteOverlay.Selection())
            assertTrue(runCatching { store.apply(preview, ClashRouteOverlay.Selection()) }.isFailure)
            val data = NetworkProfileStore(app)
            val saved = data.read()
            val group = preview.additions.groups.single().id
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
            val entries = BackupCodec.decrypt(vault.export("fixture-only".toCharArray()), "fixture-only".toCharArray())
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
}
