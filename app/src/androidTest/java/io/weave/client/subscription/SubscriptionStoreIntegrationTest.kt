package io.weave.client.subscription

import android.content.Context
import android.content.ContextWrapper
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.weave.client.ui.finishSubscriptionWrite
import io.weave.client.core.diagnostics.PrivateCoreConnections
import org.json.JSONArray
import org.json.JSONObject
import io.weave.client.security.AndroidKeystoreSecretBox
import io.weave.client.security.SecretBox
import io.weave.client.data.crossProcessPreferences
import java.io.File
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SubscriptionStoreIntegrationTest {
    private fun isolated(block: (Context) -> Unit) {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val root = Files.createTempDirectory(context.cacheDir.toPath(), "store-test-").toFile()
        val wrapper = object : ContextWrapper(context) {
            override fun getApplicationContext(): Context = this
            override fun getNoBackupFilesDir(): File = root
            override fun getApplicationInfo() = android.content.pm.ApplicationInfo(context.applicationInfo).apply { dataDir = root.absolutePath }
            override fun getSharedPreferences(name: String, mode: Int) =
                context.getSharedPreferences(root.name + name, mode)
        }
        try { block(wrapper) } finally { root.deleteRecursively() }
    }

    @Test fun exportedNodeQrReadsBackWithTheSameCredentialsAndName() = isolated { context ->
        val parser = SubscriptionPayloadParser()
        val fields = parser.runtimeNodes("trojan://p%40ss%23word@example.com:443?sni=example.com#Office").single()
        val link = checkNotNull(NodeShareLink.export(fields))
        val image = io.weave.client.transfer.QrCodeGenerator.create(link)
        val text = runBlocking { QrCodeImageReader(context).readBitmap(image) }
        assertEquals(link, text)
        val decoded = QrSubscriptionDecoder().decode(checkNotNull(text)) as QrSubscriptionInput.InlinePayload
        assertEquals(fields, parser.runtimeNodes(decoded.payload).single())
    }

    @Test fun malformedNodeOptionsBlockAutomaticCandidatesButNotExplicitFixedRoutes() = isolated { context ->
        val box = AndroidKeystoreSecretBox()
        val store = SubscriptionSecretStore(context, box)
        val body = "proxies: [{name: Main, type: socks5, server: 192.0.2.10, port: 1080}," +
            "{name: Spare, type: socks5, server: 192.0.2.11, port: 1080}]"
        val parsed = SubscriptionPayloadParser().parse(body)
        val saved = store.save("Malformed options", "inline://fixture", body, parsed,
            id = "11111111-1111-1111-1111-111111111111")
        val main = saved.nodes.first()
        val prefs = context.crossProcessPreferences("encrypted_subscriptions_v1")
        val key = "subscription." + saved.id + ".node_options"
        fun inject(text: String): String {
            val ciphertext = box.encrypt(text.encodeToByteArray(), (saved.id + ":node-options:v1").encodeToByteArray())
            assertTrue(prefs.edit().putString(key, ciphertext).commit())
            return ciphertext
        }
        val good = SubscriptionOptions.DEFAULT.copy(aliases = mapOf(main.id to "My exit"),
            hiddenIds = setOf(main.id), maxMultiplier = 2.0)
        inject(requireNotNull(good.encodeNodeOptions()))
        assertEquals(good, SubscriptionSecretStore(context, box).get(saved.id)!!.options)
        inject("{}")
        assertFalse(SubscriptionSecretStore(context, box).get(saved.id)!!.optionsUnreadable)
        for (bad in listOf("""{"aliases":[] }""", """{"aliases":{"a":42}}""", """{"hidden":{}}""",
            """{"hidden":[42]}""", """{"hidden":null}""", """{"limit":"2"}""", """{"limit":null}""")) {
            val ciphertext = inject(bad)
            val unreadable = SubscriptionSecretStore(context, box)
            assertTrue("Declared malformed node option must be unreadable", unreadable.get(saved.id)!!.optionsUnreadable)
            assertThrows(IllegalStateException::class.java) { unreadable.backupRows() }
            assertEquals(ciphertext, context.crossProcessPreferences("encrypted_subscriptions_v1").getString(key, null))
        }
        val reopened = SubscriptionSecretStore(context, box)
        val assembler = io.weave.client.core.engine.MihomoConfigAssembler(context, reopened)
        val auto = io.weave.client.domain.RouteTarget(io.weave.client.domain.RouteKind.AUTO, "", saved.id)
        val fixed = io.weave.client.domain.RouteTarget(io.weave.client.domain.RouteKind.FIXED, "", saved.id, main.id)
        val mode = io.weave.client.domain.RoutingMode.RULE
        fun groups(yaml: String): Map<String, Map<*, *>> =
            (ClashYamlCodec.read(yaml)["proxy-groups"] as List<*>).map { it as Map<*, *> }
                .associateBy { it["name"] as String }
        val autoGroup = "sub." + saved.id + ".auto"
        val rejected = groups(assembler.assemble(emptyList(), mode, auto).yaml)
        assertEquals(listOf("REJECT"), rejected.getValue(autoGroup)["proxies"])
        val fixedResult = groups(assembler.assemble(emptyList(), mode, fixed).yaml)
        val fixedGroup = fixedResult.getValue("node." + saved.id + "." + main.id)
        assertEquals("select", fixedGroup["type"])
        assertEquals(listOf("provider_" + saved.id.filter(Char::isLetterOrDigit)), fixedGroup["use"])
        val fixedFilter = Regex(fixedGroup["filter"] as String)
        assertTrue(fixedFilter.matches("weave:" + saved.id.take(8) + ":" + main.name))
        assertFalse(fixedFilter.matches("weave:" + saved.id.take(8) + ":" + saved.nodes[1].name))
        val cross = io.weave.client.domain.NetworkPreferences(strategyScope = io.weave.client.domain.StrategyScope.CROSS_SUBSCRIPTION)
        assertEquals(listOf("REJECT"), groups(assembler.assemble(emptyList(), mode, auto,
            networkPreferences = cross).yaml).getValue("WEAVE-CROSS-AUTO")["proxies"])

        val refs = saved.nodes.map { io.weave.client.routing.NodeRef(saved.id, it.id) }
        val automatic = io.weave.client.routing.CustomProxyGroup(name = "automatic fixture", members = refs)
        val selected = io.weave.client.routing.CustomProxyGroup(name = "selected fixture",
            strategy = io.weave.client.routing.CustomGroupStrategy.SELECT, members = refs)
        val dynamic = io.weave.client.routing.CustomProxyGroup(name = "dynamic fixture", members = emptyList(),
            memberFilter = io.weave.client.routing.MemberFilter(saved.id))
        io.weave.client.routing.CustomProxyGroupStore(context, box).save(listOf(automatic, selected, dynamic))
        fun route(pkg: String, group: io.weave.client.routing.CustomProxyGroup) =
            io.weave.client.domain.AppRoute(pkg, pkg, "", io.weave.client.domain.RouteTarget(
                io.weave.client.domain.RouteKind.GROUP, "", groupId = group.id), 0L)
        val routed = assembler.assemble(listOf(route("fixture.auto", automatic), route("fixture.select", selected),
            route("fixture.dynamic", dynamic)), mode, fixed)
        val routedGroups = groups(routed.yaml)
        assertEquals(listOf("REJECT"), routedGroups.getValue("group." + automatic.id)["proxies"])
        assertEquals(refs.map { "node." + it.subscriptionId + "." + it.nodeId },
            routedGroups.getValue("group." + selected.id)["proxies"])
        assertFalse("group." + dynamic.id in routedGroups)
        assertTrue((ClashYamlCodec.read(routed.yaml)["rules"] as List<*>).contains("PROCESS-NAME,fixture.dynamic,REJECT"))

        val healthy = store.save("Healthy", "inline://fixture", body, parsed,
            id = "22222222-2222-2222-2222-222222222222")
        val mixed = groups(assembler.assemble(emptyList(), mode, auto, networkPreferences = cross).yaml)
            .getValue("WEAVE-CROSS-AUTO")
        val exclude = Regex(mixed["exclude-filter"] as String)
        assertTrue(exclude.matches("weave:" + saved.id.take(8) + ":" + main.name))
        assertFalse(exclude.matches("weave:" + healthy.id.take(8) + ":" + main.name))
    }

    @Test fun nodeEditsSurviveRefreshAndFallbackIsOneWay() = isolated { context ->
        val store = SubscriptionSecretStore(context)
        val body = "proxies: [{name: Main, type: socks5, server: 192.0.2.10, port: 1080}," +
            "{name: Spare, type: socks5, server: 192.0.2.11, port: 1080}," +
            "{name: 'Extra 2x', type: socks5, server: 192.0.2.12, port: 1080}]"
        fun save(id: String) = store.save("Fixture", "https://example.com/a", body, SubscriptionPayloadParser().parse(body), id)
        val first = save(java.util.UUID.randomUUID().toString())
        val main = first.nodes.first()
        val spare = first.nodes[1]
        val editor = store.optionsEditor(first.id)
        val options = editor.options.copy(aliases = mapOf(main.id to "My exit"), hiddenIds = setOf(main.id), maxMultiplier = 1.0)
        store.saveOptions(first.id, editor, options)
        save(first.id)
        val reopened = SubscriptionSecretStore(context)
        val current = reopened.get(first.id)!!
        val projected = projectStoredSubscriptionNodes(listOf(current))
        assertTrue(projected.first().hidden)
        assertEquals("My exit", projected.first().displayName)
        assertEquals("Main", projected.first().name)
        assertEquals(main.id, projected.first().id)
        assertThrows(IllegalStateException::class.java) { reopened.saveOptions(first.id, editor, options) }
        val assembled = io.weave.client.core.engine.MihomoConfigAssembler(context, reopened).assemble(
            emptyList(), io.weave.client.domain.RoutingMode.RULE,
            io.weave.client.domain.RouteTarget(io.weave.client.domain.RouteKind.AUTO, "Auto", first.id))
        assertTrue(assembled.yaml.lineSequence().any { "exclude-filter" in it && "Main" in it && "Extra" in it })
        assertFalse("My exit" in assembled.yaml)
        val settings = io.weave.client.data.RuntimeSettingsStore(context)
        settings.setDefaultRouteTarget(io.weave.client.domain.RouteTarget(io.weave.client.domain.RouteKind.FIXED,
            "", first.id, main.id))
        val plans = io.weave.client.data.FallbackStore(context)
        val primary = io.weave.client.routing.NodeRef(first.id, main.id)
        val backup = io.weave.client.routing.NodeRef(first.id, spare.id)
        val manual = plans.configure(plans.read(), primary, backup, false)
        assertEquals(manual.plan, plans.activePlan())
        assertFalse(plans.switch(manual.plan!!, true, 1234) { true })
        assertFalse(plans.switch(manual.plan, false, 1234) { false })
        val auto = plans.configure(manual, primary, backup, true).plan!!
        assertFalse(plans.switch(manual.plan, false, 1234) { true })
        assertTrue(plans.switch(auto, true, 1234) { true })
        assertEquals(spare.id, settings.defaultRouteTarget()?.nodeId)
        assertFalse(plans.switch(auto, true, 2345) { true })
        assertNull(plans.read().plan)
        assertEquals(auto, plans.read().last)
        assertEquals(1234L, plans.read().time)
    }

    @Test fun malformedFallbackConsentCannotAuthorizeAutomaticExitChange() = isolated { context ->
        val store = SubscriptionSecretStore(context)
        val body = "proxies: [{name: Main, type: socks5, server: 192.0.2.10, port: 1080}," +
            "{name: Spare, type: socks5, server: 192.0.2.11, port: 1080}]"
        val saved = store.save("Fallback fixture", "inline://fixture", body, SubscriptionPayloadParser().parse(body))
        val primary = io.weave.client.routing.NodeRef(saved.id, saved.nodes.first().id)
        val spare = io.weave.client.routing.NodeRef(saved.id, saved.nodes[1].id)
        val settings = io.weave.client.data.RuntimeSettingsStore(context)
        val fixed = io.weave.client.domain.RouteTarget(io.weave.client.domain.RouteKind.FIXED,
            "", saved.id, primary.nodeId)
        settings.setDefaultRouteTarget(fixed)
        val plans = io.weave.client.data.FallbackStore(context)
        val configured = plans.configure(plans.read(), primary, spare, false)
        val plan = requireNotNull(configured.plan)
        val prefs = context.crossProcessPreferences(io.weave.client.data.RUNTIME_SETTINGS_NAME)
        val key = io.weave.client.data.FALLBACK_KEY
        val original = plan.encode(configured.epoch)
        fun stored(json: JSONObject): String = json.toString().also { raw ->
            assertTrue(prefs.edit().putString(key, raw).commit())
        }
        for (value in listOf("true", "TRUE", 1, JSONObject.NULL)) {
            val raw = stored(JSONObject(original).put("automatic", value))
            val active = requireNotNull(plans.activePlan())
            assertEquals(plan, active)
            assertFalse(plans.switch(active, true, 1234L) { true })
            assertEquals(fixed, settings.defaultRouteTarget())
            assertEquals(raw, prefs.getString(key, null))
        }
        val legacy = JSONObject(original).apply { remove("automatic") }
        stored(legacy)
        assertEquals(plan, plans.activePlan())
        for (field in listOf("primary","from","provider","to","token")) {
            val raw = stored(JSONObject(original).put(field, 1))
            assertThrows(IllegalArgumentException::class.java) { plans.activePlan() }
            assertEquals(fixed, settings.defaultRouteTarget())
            assertEquals(raw, prefs.getString(key, null))
        }
        stored(JSONObject(original))
        val approved = requireNotNull(plans.configure(plans.read(), primary, spare, true).plan)
        assertTrue(approved.automatic)
        assertFalse(plans.switch(approved, true, 1234L) { false })
        assertEquals(fixed, settings.defaultRouteTarget())
    }

    @Test fun brokenOptionsAreIsolatedUntilExplicitRepair() = isolated { context ->
        val store = SubscriptionSecretStore(context)
        val body = "proxies: [{name: Traffic, type: socks5, server: 192.0.2.10, port: 1080}," +
            "{name: Test, type: socks5, server: 192.0.2.11, port: 1080}]"
        val parsed = SubscriptionPayloadParser().parse(body)
        val broken = store.save("One", "https://example.com/a", body, parsed).id
        val healthy = store.save("Two", "https://example.com/b", body, parsed).id
        val custom = SubscriptionOptions("Fixture/1", true, listOf("traffic"))
        store.saveOptions(healthy, store.optionsEditor(healthy), custom)
        val field = "subscription.$broken.options"
        val invalidPlaintext = AndroidKeystoreSecretBox().encrypt("Fixture/1\ninvalid".encodeToByteArray(),
            "$broken:options:v1".encodeToByteArray())
        for (bad in listOf("invalid envelope", invalidPlaintext)) {
            store.saveOptions(broken, store.optionsEditor(broken), custom)
            assertTrue(context.crossProcessPreferences("encrypted_subscriptions_v1").edit().putString(field, bad).commit())
            val profile = withValidatedStartupSubscriptionIndexes {
                io.weave.client.routing.GroupProfileStore(context, SubscriptionRepository(context)).read()
            }
            assertEquals(2, profile.subscriptions.size)
            assertEquals(0, profile.subscriptions.single { it.id == broken }.hiddenCount)
            assertEquals(1, profile.subscriptions.single { it.id == healthy }.hiddenCount)
            val reopened = SubscriptionSecretStore(context)
            assertEquals(2, reopened.list().size)
            assertEquals(SubscriptionOptions.DEFAULT, reopened.get(broken)!!.options)
            assertFalse(reopened.quotaSnapshot(broken).options.retryViaProxy)
            assertEquals(custom, reopened.get(healthy)!!.options)
            val yaml = io.weave.client.core.engine.MihomoConfigAssembler(context, reopened).assemble(
                emptyList(), io.weave.client.domain.RoutingMode.RULE,
                io.weave.client.domain.RouteTarget(io.weave.client.domain.RouteKind.AUTO, "Auto", broken)).yaml
            assertTrue("sub.$broken.auto" in yaml)
            val repair = reopened.optionsEditor(broken)
            assertTrue(repair.unreadable)
            assertEquals(listOf("Traffic", "Test"), repair.nodeNames)
            assertEquals(SubscriptionOptions.DEFAULT, repair.options)
            assertEquals(bad, context.crossProcessPreferences("encrypted_subscriptions_v1").getString(field, null))
            assertThrows(IllegalStateException::class.java) { reopened.exportAllForBackup() }
            reopened.saveOptions(broken, repair, SubscriptionOptions.DEFAULT)
            assertFalse(reopened.optionsEditor(broken).unreadable)
            assertFalse(context.crossProcessPreferences("encrypted_subscriptions_v1").contains(field))
            assertThrows(IllegalStateException::class.java) { reopened.saveOptions(broken, repair, custom) }
            assertEquals(body, reopened.readPayload(broken))
            assertEquals(custom, reopened.get(healthy)!!.options)
        }
    }

    @Test fun incompleteProviderCountersStayUnknownAfterReopening() = isolated { context ->
        val store = SubscriptionSecretStore(context)
        val body = "proxies: [{name: Test, type: socks5, server: 192.0.2.11, port: 1080}]"
        val id = store.save("Test", "https://example.com/", body, SubscriptionPayloadParser().parse(body)).id
        store.recordRemoteMetadata(id, SubscriptionUsage.parse("total=100;expire=55"), null)
        val repo = SubscriptionRepository(context)
        assertTrue(repo.loadMetadata().single().quota!!.incompleteCounters)
        assertEquals(55000L, repo.loadMetadata().single().quota!!.expireAtMillis)
        store.recordRemoteMetadata(id, SubscriptionUsage.parse("upload=0;download=0;total=100"), null)
        assertFalse(repo.loadMetadata().single().quota!!.incompleteCounters)
    }

    @Test fun proxyRetryRequiresOneMatchingTunnelExit() {
        val destination = java.net.InetAddress.getByName("192.0.2.9")
        fun row(exit: String) = JSONObject().put("metadata", JSONObject()
            .put("type", "Tun").put("network", "tcp").put("sourcePort", "12000")
            .put("destinationPort", 443).put("destinationIP", "192.0.2.9"))
            .put("chains", JSONArray().put(exit).put("sub.test.auto"))
        val match = row("weave:12345678:Test")
        fun accepts(rows: JSONArray) = PrivateCoreConnections.proxyFlow(rows, 12000, destination, 443)
        assertTrue(accepts(JSONArray().put(match)))
        assertTrue(accepts(JSONArray().put(row("chain:123:Test"))))
        for (exit in listOf("DIRECT", "WEAVE-DIRECT", "REJECT", "unknown")) {
            assertFalse(accepts(JSONArray().put(row(exit))))
        }
        assertFalse(accepts(JSONArray().put(match).put(match)))
        assertFalse(PrivateCoreConnections.proxyFlow(JSONArray().put(match), 12001, destination, 443))
        assertFalse(PrivateCoreConnections.proxyFlow(JSONArray().put(match), 12000, destination, 8443))
        assertFalse(PrivateCoreConnections.proxyFlow(JSONArray().put(match), 12000,
            java.net.InetAddress.getByName("192.0.2.10"), 443))
    }

    @Test fun changingAnAddressAuditsBeforeWritingAndNeverForwardsThePrivateHeader() = isolated { context -> runBlocking {
        val store = SubscriptionSecretStore(context)
        val body = "proxies: [{name: Test, type: socks5, server: 192.0.2.10, port: 1080}]"
        val original = "https://example.com/a"
        val replacement = "https://other.example.com/b"
        val saved = store.save("Source", original, body, SubscriptionPayloadParser().parse(body))
        val epoch = store.optionsEditor(saved.id).epoch
        store.saveOptions(saved.id, store.optionsEditor(saved.id), SubscriptionOptions("Fixture/1"))
        var status = 503
        val headers = mutableListOf<String?>()
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            headers += chain.request().header("User-Agent")
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(status).message("fixture")
                .body(body.replace("1080", "1081").toResponseBody()).build()
        }.build()
        val repo = SubscriptionRepository(context, SafeSubscriptionFetcher(client = client), store = store)
        val before = store.readForUpdate(saved.id).revision
        assertTrue(runCatching { repo.previewRemote(saved.id, saved.name, replacement, epoch) }.isFailure)
        assertEquals(before, store.readForUpdate(saved.id).revision)
        assertNull(store.checkpointState(saved.id).previous)
        status = 200
        val preview = repo.previewRemote(saved.id, saved.name, replacement, epoch)
        assertTrue(preview.audit.findings.any { it.code == "source_host" })
        assertEquals(original, store.readUrl(saved.id))
        assertEquals(body, store.readPayload(saved.id))
        repo.applyReview(preview.token, false)
        assertEquals(replacement, store.readUrl(saved.id))
        assertEquals(saved.name, store.get(saved.id)!!.name)
        assertEquals(saved.nodes, store.get(saved.id)!!.nodes)
        assertEquals(listOf(SubscriptionClientIdentity.USER_AGENT, SubscriptionClientIdentity.USER_AGENT), headers)
        assertTrue(store.readPayload(saved.id).contains("1081"))
    } }

    @Test fun reviewedAddressChangeRetainsIdentityAndEncryptedPreviousVersion() = isolated { context -> runBlocking {
        val store = SubscriptionSecretStore(context)
        val repo = SubscriptionRepository(context, store = store)
        val parser = SubscriptionPayloadParser()
        fun body(port: Int) = "proxies: [{name: Fixture, type: socks5, server: 192.0.2.10, port: $port}]"
        val old = store.save("Test", "https://example.com/a", body(1080), parser.parse(body(1080)))
        val id = old.id
        store.save("Pair", "https://example.com/b", body(1080), parser.parse(body(1080)))
        store.changeReviewTags(repo.exactNodeReview().groups.single(), "Keep")
        val options = SubscriptionOptions("Example/1", true, listOf("Fixture"))
        val initial = store.optionsEditor(id)
        store.saveOptions(id, initial, options)
        assertTrue(runCatching { store.saveOptions(id, initial, SubscriptionOptions.DEFAULT) }.isFailure)
        val index = File(context.applicationInfo.dataDir, "shared_prefs/encrypted_subscriptions_v1.xml")
        assertFalse(index.readText().contains("Example/1"))
        val previous = store.readForUpdate(id)
        store.saveReviewed(id, previous.revision, old.name, "https://other.example.com/b",
            body(1081), parser.parse(body(1081)), SubscriptionImportCounts(1, 0, 0, 1))
        val reopened = SubscriptionSecretStore(context)
        val active = requireNotNull(reopened.get(id))
        assertEquals(old.nodes, active.nodes)
        assertEquals(SubscriptionOptions(hiddenWords = listOf("Fixture")), active.options)
        assertEquals("Keep", reopened.reviewBody(id, 100000)!!.labels[old.nodes.single().id])
        assertTrue(repo.loadNodes(id).single().hidden)
        val token = requireNotNull(reopened.checkpointState(id).previous)
        val preview = repo.previewCheckpoint(id, token)
        assertEquals(body(1081), reopened.readPayload(id))
        repo.applyReview(preview.token, true)
        assertTrue(reopened.readPayload(id).contains("1080"))
        assertEquals(old.nodes, reopened.get(id)!!.nodes)
        assertFalse(reopened.dueForScheduledRefresh(id, System.currentTimeMillis(), 6))
        assertTrue(runCatching { reopened.readCheckpoint(id, token) }.isFailure)
        assertEquals(2, File(context.noBackupFilesDir, "subscriptions").listFiles()!!.count { it.name.startsWith(id) })
        reopened.delete(id)
        assertTrue(File(context.noBackupFilesDir, "subscriptions").listFiles()!!.none { it.name.startsWith(id) })
    } }

    @Test fun automaticGroupExcludesHiddenNodesButFixedReferencesSurvive() = isolated { context ->
        val store = SubscriptionSecretStore(context)
        val body = "proxies: [{name: Hidden, type: socks5, server: 192.0.2.11, port: 1080}," +
            "{name: Visible, type: socks5, server: 192.0.2.12, port: 1080}]"
        val row = store.save("Test", "https://example.com/", body, SubscriptionPayloadParser().parse(body))
        val id = row.id
        store.saveOptions(id, store.optionsEditor(id), SubscriptionOptions(hiddenWords = listOf("Hidden")))
        val assembler = io.weave.client.core.engine.MihomoConfigAssembler(context, store)
        val fixed = io.weave.client.domain.RouteTarget(io.weave.client.domain.RouteKind.FIXED, "Hidden", id, row.nodes.first().id)
        val route = io.weave.client.domain.AppRoute("com.example.test", "Test", "T", fixed, 0L)
        val yaml = assembler.assemble(listOf(route), io.weave.client.domain.RoutingMode.RULE,
            io.weave.client.domain.RouteTarget(io.weave.client.domain.RouteKind.AUTO, "Auto", id),
            mapOf("com.example.test" to 12345)).yaml
        assertTrue(yaml.lineSequence().any { "exclude-filter:" in it && "Hidden" in it && "Visible" !in it })
        assertTrue(yaml.contains("node.$id." + row.nodes.first().id))
        assertEquals(2, store.get(id)!!.nodeCount)
    }

    @Test fun repositoryImportsTextAndRestoresNodesAfterRecreation() = isolated { context ->
        val repository = SubscriptionRepository(context)
        val inputs = listOf(
            "socks5://127.0.0.1:1080#Smoke",
            "proxies: [{name: '\uD83C\uDDEF\uD83C\uDDF5 Tokyo', type: socks5, server: 127.0.0.1, port: 1081}]",
        )
        inputs.forEach { input ->
            val record = runBlocking { repository.importText("", input) }
            assertEquals(1, record.nodeCount)
            assertEquals(1, repository.loadNodes(record.id).size)
            assertEquals(repository.loadNodes(record.id), SubscriptionRepository(context).loadNodes(record.id))
        }
    }

    @Test fun postCommitReadFailuresAllowReadOnlyRecoveryOfImportAndRename() = isolated { context ->
        val repository = SubscriptionRepository(context)
        val store = SubscriptionSecretStore(context)
        var id: String? = null
        runBlocking {
            finishSubscriptionWrite(
                save = { repository.importText("First", "socks5://127.0.0.1:1080#Fixture") },
                refresh = { throw java.io.IOException("node list unavailable") },
                onSaved = { subscription, fresh -> assertFalse(fresh); id = subscription.id },
                onNotSaved = { fail("confirmed import reported as failed: $it") },
            )
            val committedId = requireNotNull(id)
            val payload = store.readPayload(committedId)
            finishSubscriptionWrite(
                save = { repository.rename(committedId, "Second") },
                refresh = { throw java.io.IOException("editor unavailable") },
                onSaved = { subscription, fresh -> assertFalse(fresh); assertEquals("Second", subscription.name) },
                onNotSaved = { fail("confirmed rename reported as failed: $it") },
            )
            val reopened = SubscriptionRepository(context)
            assertEquals(listOf(committedId), reopened.loadMetadata().map { it.id })
            assertEquals("Second", reopened.loadEditor(committedId).name)
            assertEquals(payload, SubscriptionSecretStore(context).readPayload(committedId))
            assertEquals(1, reopened.loadNodes(committedId).size)
        }
    }

    @Test fun checkpointIsOptInBoundedOfflineAndNeverFollowsDifferentSource() = isolated { context ->
        val store = SubscriptionSecretStore(context)
        val repo = SubscriptionRepository(context)
        val parser = SubscriptionPayloadParser()
        val first = "proxies: [{name: First, type: socks5, server: 127.0.0.1, port: 1080}]"
        val second = first.replace("First", "Second")
        val source = "https://example.invalid/test"
        val record = store.save("Local", source, first, parser.parse(first))
        val id = record.id
        assertNull(store.checkpointState(id).checkpoint)
        store.changeCheckpoint(id, store.checkpointState(id), true)
        val pinned = store.checkpointState(id)
        store.save("Local", source, second, parser.parse(second), id)
        assertThrows(IllegalStateException::class.java) { store.changeCheckpoint(id, pinned, false) }
        assertEquals(2, File(context.noBackupFilesDir, "subscriptions").listFiles()!!.count { it.extension == "enc" })
        runBlocking {
            val candidate = repo.previewCheckpoint(id)
            assertEquals(listOf("First"), candidate.addedNames)
            assertEquals(listOf("Second"), candidate.removedNames)
            assertEquals(second, store.readPayload(id))
            repo.applyReview(candidate.token, true)
            assertEquals(listOf("First"), repo.loadNodes(id).map { it.name })
            assertEquals(source, store.readUrl(id))
        }
        store.save("Local", "https://example.invalid/replacement", second, parser.parse(second), id)
        assertNull(store.checkpointState(id).checkpoint)
        assertEquals(1, File(context.noBackupFilesDir, "subscriptions").listFiles()!!.count { it.extension == "enc" })
        store.changeCheckpoint(id, store.checkpointState(id), true)
        store.delete(id)
        assertTrue(File(context.noBackupFilesDir, "subscriptions").listFiles()!!.isEmpty())
    }

    @Test fun checkpointCaptionIsBoundToThePinAndOptionalForOlderVersions() = isolated { context ->
        val store = SubscriptionSecretStore(context)
        val parser = SubscriptionPayloadParser()
        val first = "proxies: [{name: One, type: socks5, server: 127.0.0.1, port: 1080}]"
        val second = first.dropLast(1) + ", {name: Two, type: socks5, server: 127.0.0.1, port: 1081}]"
        val url = "https://example.invalid/caption"
        val id = store.save("Local", url, first, parser.parse(first)).id
        // Transactional preferences are point-in-time snapshots; store writes use another instance.
        fun prefs() = context.crossProcessPreferences("encrypted_subscriptions_v1")
        val field = "subscription.$id.checkpoint_info"
        val before = System.currentTimeMillis()
        val pinned = store.changeCheckpoint(id, store.checkpointState(id), true)
        val info = requireNotNull(pinned.details)
        assertTrue(info.savedAtMillis in before..System.currentTimeMillis())
        assertEquals(1, info.nodeCount)
        val oldBox = requireNotNull(prefs().getString(field, null))
        store.save("Local", url, second, parser.parse(second), id)
        val reopened = SubscriptionSecretStore(context)
        assertEquals(info, reopened.checkpointState(id).details)
        val replacement = reopened.changeCheckpoint(id, reopened.checkpointState(id), true)
        assertEquals(2, replacement.details?.nodeCount)
        // Ciphertext from another generation must not label the new pin.
        assertTrue(prefs().edit().putString(field, oldBox).commit())
        assertNull(reopened.checkpointState(id).details)
        assertEquals(second, reopened.readCheckpoint(id).payload)
        // Existing pins predate the optional caption. They must still render and restore.
        assertTrue(prefs().edit().remove(field).commit())
        assertNull(reopened.checkpointState(id).details)
        assertEquals(second, reopened.readCheckpoint(id).payload)
        reopened.changeCheckpoint(id, reopened.checkpointState(id), true)
        val remaining = reopened.changeCheckpoint(id, reopened.checkpointState(id), false)
        assertEquals(info, remaining.details)
        val cleared = reopened.changeCheckpoint(id, remaining, false)
        assertNull(cleared.details)
        assertFalse(prefs().contains(field))
        reopened.changeCheckpoint(id, cleared, true)
        reopened.save("Local", "https://example.invalid/other", first, parser.parse(first), id)
        assertFalse(prefs().contains(field))
    }

    @Test fun unreadableLegacyPinCannotBeSilentlyEvictedDuringPromotion() = isolated { context ->
        val store = SubscriptionSecretStore(context)
        val parser = SubscriptionPayloadParser()
        val source = "https://example.invalid/promotion"
        fun body(name: String) = "proxies: [{name: $name, type: socks5, server: 127.0.0.1, port: 1080}]"
        val id = store.save("Local", source, body("First"), parser.parse(body("First"))).id
        val original = requireNotNull(store.changeCheckpoint(id, store.checkpointState(id), true).checkpoint)
        val prefs = context.crossProcessPreferences("encrypted_subscriptions_v1")
        val field = "subscription.$id.checkpoint_nodes"
        val legacy = requireNotNull(prefs.getString("subscription.$id.node_metadata_encrypted", null))
        store.save("Local", source, body("Second"), parser.parse(body("Second")), id)
        val before = store.checkpointState(id)
        for (broken in listOf(null, "broken")) {
            assertTrue(prefs.edit().putString(field, broken).commit())
            assertTrue(runCatching { store.changeCheckpoint(id, before, true) }.isFailure)
            assertEquals(before, store.checkpointState(id))
        }
        assertTrue(prefs.edit().putString(field, legacy).commit())
        assertEquals(body("First"), store.readCheckpoint(id, original).payload)
        assertTrue(prefs.edit().putString(field, "broken").commit())
        val cleared = store.changeCheckpoint(id, before, false, original)
        assertTrue(cleared.history.isEmpty())
        assertEquals(before.generation, store.changeCheckpoint(id, cleared, true).checkpoint)
    }

    @Test fun twoPinnedGenerationsRestoreIndependentlyAndEvictionInvalidatesOnlyTheSelectedPin() = isolated { context -> runBlocking {
        val store = SubscriptionSecretStore(context)
        val parser = SubscriptionPayloadParser()
        val source = "https://example.invalid/two-pins"
        fun body(name: String) = "proxies: [{name: $name, type: socks5, server: 127.0.0.1, port: 1080}]"
        val first = store.save("Local", source, body("First"), parser.parse(body("First")))
        val id = first.id
        val v1 = requireNotNull(store.changeCheckpoint(id, store.checkpointState(id), true).checkpoint)
        // Exercise migration of old installations: their primary index used the active index envelope.
        fun prefs() = context.crossProcessPreferences("encrypted_subscriptions_v1")
        val legacyNodes = requireNotNull(prefs().getString("subscription.$id.node_metadata_encrypted", null))
        assertTrue(prefs().edit().putString("subscription.$id.checkpoint_nodes", legacyNodes).commit())
        val second = store.save("Local", source, body("Second"), parser.parse(body("Second")), id)
        val v2 = requireNotNull(store.changeCheckpoint(id, store.checkpointState(id), true).checkpoint)
        assertTrue(requireNotNull(prefs().getString("subscription.$id.checkpoint_older_nodes", null)).startsWith("v2:"))
        store.save("Local", source, body("Third"), parser.parse(body("Third")), id)

        val reopened = SubscriptionSecretStore(context)
        val repo = SubscriptionRepository(context)
        assertEquals(listOf(v2, v1), reopened.checkpointState(id).history.map { it.generation })
        val primaryNodes = "subscription.$id.checkpoint_nodes"
        val goodPrimary = requireNotNull(prefs().getString(primaryNodes, null))
        assertTrue(prefs().edit().putString(primaryNodes, "broken").commit())
        assertTrue(runCatching { repo.previewCheckpoint(id, v2) }.isFailure)
        val earlier = repo.previewCheckpoint(id, v1)
        assertEquals(listOf("First"), earlier.addedNames)
        assertTrue(prefs().edit().putString(primaryNodes, goodPrimary).commit())
        // Fail publication after the restored payload is staged. Neither slot nor the live
        // subscription may change, and a successful retry must still preserve the saved ID.
        val beforeRestore = reopened.checkpointState(id)
        val files = File(context.noBackupFilesDir, "subscriptions")
        val beforeFiles = files.listFiles().orEmpty().map(File::getName).toSet()
        val failedRestoreIndex = File(context.applicationInfo.dataDir, "shared_prefs/encrypted_subscriptions_v1.xml.new")
        assertTrue(failedRestoreIndex.mkdir())
        val fault = File(failedRestoreIndex, "fixture").apply { writeText("block atomic publication") }
        try {
            assertTrue(runCatching { repo.applyReview(earlier.token, true) }.isFailure)
            val fromDisk = SubscriptionSecretStore(context)
            assertEquals(body("Third"), fromDisk.readPayload(id))
            assertEquals(beforeRestore, fromDisk.checkpointState(id))
            assertEquals(body("First"), fromDisk.readCheckpoint(id, v1).payload)
            assertEquals(body("Second"), fromDisk.readCheckpoint(id, v2).payload)
            assertEquals(beforeFiles, files.listFiles().orEmpty().map(File::getName).toSet())
        } finally {
            assertTrue(fault.delete())
            assertTrue(failedRestoreIndex.delete())
        }
        val restored = repo.applyReview(earlier.token, true)
        assertEquals(first.nodes.single().id, reopened.get(id)!!.nodes.single().id)
        assertEquals(id, restored.subscription.id)
        val latest = repo.previewCheckpoint(id, v2)
        assertEquals(listOf("Second"), latest.addedNames)
        repo.applyReview(latest.token, true)
        assertEquals(second.nodes.single().id, reopened.get(id)!!.nodes.single().id)

        val toEvict = repo.previewCheckpoint(id, v1)
        val full = reopened.checkpointState(id)
        // Force AtomicFile's staging write to fail without touching the live index.
        val staging = File(context.applicationInfo.dataDir, "shared_prefs/encrypted_subscriptions_v1.xml.new")
        assertTrue(staging.mkdir())
        val blocker = File(staging, "non-empty")
        blocker.writeText("fixture")
        try {
            assertTrue(runCatching { reopened.changeCheckpoint(id, full, true) }.isFailure)
        } finally {
            assertTrue(blocker.delete())
            assertTrue(staging.delete())
        }
        assertEquals(full, reopened.checkpointState(id))
        assertEquals(body("First"), reopened.readCheckpoint(id, v1).payload)
        val nowPinned = reopened.changeCheckpoint(id, full, true)
        assertEquals(2, nowPinned.history.size)
        assertEquals(v2, nowPinned.history.last().generation)
        assertTrue(runCatching { repo.applyReview(toEvict.token, true) }.isFailure)
        assertTrue(runCatching { reopened.readCheckpoint(id, v1) }.isFailure)
        val removed = reopened.changeCheckpoint(id, nowPinned, keep = false, removeGeneration = v2)
        assertEquals(listOf(nowPinned.generation), removed.history.map { it.generation })
        assertEquals(1, File(context.noBackupFilesDir, "subscriptions").listFiles()!!.count { it.extension == "enc" })
        reopened.save("Local", "https://example.invalid/new-source", body("Third"), parser.parse(body("Third")), id)
        assertTrue(reopened.checkpointState(id).history.isEmpty())
        reopened.delete(id)
        assertTrue(File(context.noBackupFilesDir, "subscriptions").listFiles()!!.isEmpty())
    } }

    @Test fun differentHistoricalCiphertextCannotReplaceTheVersionBeingReviewed() = isolated { context -> runBlocking {
        val store = SubscriptionSecretStore(context)
        val parser = SubscriptionPayloadParser()
        val source = "https://example.invalid/bound-pins"
        fun body(name: String) = "proxies: [{name: $name, type: socks5, server: 127.0.0.1, port: 1080}]"
        val id = store.save("Local", source, body("First"), parser.parse(body("First"))).id
        val v1 = requireNotNull(store.changeCheckpoint(id, store.checkpointState(id), true).checkpoint)
        store.save("Local", source, body("Second"), parser.parse(body("Second")), id)
        val v2 = requireNotNull(store.changeCheckpoint(id, store.checkpointState(id), true).checkpoint)
        val live = body("Live")
        store.save("Local", source, live, parser.parse(live), id)
        val repo = SubscriptionRepository(context)
        val reviewed = repo.previewCheckpoint(id, v1)
        val dir = File(context.noBackupFilesDir, "subscriptions")
        File(dir, "$id.$v1.enc").writeBytes(File(dir, "$id.$v2.enc").readBytes())
        assertTrue(runCatching { repo.applyReview(reviewed.token, true) }.isFailure)
        assertTrue(runCatching { store.readCheckpoint(id, v1) }.isFailure)
        assertEquals(listOf("Second"), repo.previewCheckpoint(id, v2).addedNames)
        assertEquals(live, store.readPayload(id))
    } }

    @Test fun ambiguousCheckpointCannotRetargetReferencesOrRevealProviderData() = isolated { context -> runBlocking {
        val parser = SubscriptionPayloadParser()
        val store = SubscriptionSecretStore(context)
        val repo = SubscriptionRepository(context)
        val source = "https://history.invalid/fixture-source-marker"
        val ambiguous = """
            proxies:
              - {name: Shared, type: vmess, server: old.invalid, port: 443, uuid: fixture-old-secret, network: ws}
              - {name: Shared, type: vmess, server: other.invalid, port: 8443, uuid: fixture-other-secret, network: grpc}
        """.trimIndent()
        val safe = "proxies: [{name: Safe, type: socks5, server: 127.0.0.1, port: 1080}]"
        val id = store.save("Local", source, ambiguous, parser.parse(ambiguous)).id
        val older = requireNotNull(store.changeCheckpoint(id, store.checkpointState(id), true).checkpoint)
        store.save("Local", source, safe, parser.parse(safe), id)
        val latest = requireNotNull(store.changeCheckpoint(id, store.checkpointState(id), true).checkpoint)
        val live = safe.replace("Safe", "Live")
        store.save("Local", source, live, parser.parse(live), id)
        val current = store.readForUpdate(id)
        val error = "恢复点含同名节点，无法安全恢复节点引用"
        assertEquals(error, runCatching { repo.previewCheckpoint(id, older) }.exceptionOrNull()?.message)
        val prepared = PreparedSubscription(ambiguous, parser.parse(ambiguous),
            SubscriptionImportCounts(2, 0, 0, 2), SubscriptionFormat.CLASH_YAML)
        assertEquals(error, runCatching {
            store.applyCheckpoint(id, current.revision, older, "Local", source, prepared, coroutineContext)
        }.exceptionOrNull()?.message)
        assertEquals(live, store.readPayload(id))
        assertEquals(listOf(latest, older), store.checkpointState(id).history.map { it.generation })
        repo.applyReview(repo.previewCheckpoint(id, latest).token, true)
        assertEquals("127.0.0.1", parser.runtimeNodes(store.readPayload(id)).single()["server"])
    } }

    @Test fun aUniqueHistoricalReferenceReturnsToItsSavedEndpointAndReportsRemovedLiveId() = isolated { context -> runBlocking {
        val parser = SubscriptionPayloadParser()
        val store = SubscriptionSecretStore(context)
        val source = "https://source.invalid/synthetic"
        val historical = "proxies: [{name: Solo, type: vmess, server: old.invalid, port: 443, uuid: fixture-old-secret, network: ws}]"
        val live = historical.replace("old.invalid", "current.invalid").replace("fixture-old-secret", "fixture-live-secret")
            .replace("network: ws", "network: grpc")
        val original = store.save("Local", source, historical, parser.parse(historical))
        val id = original.id
        val historicalId = original.nodes.single().id
        val pin = requireNotNull(store.changeCheckpoint(id, store.checkpointState(id), true).checkpoint)
        store.save("Local", source, live, parser.parse(live), id)
        // Emulate an upgraded catalog where the current index has a different ID for the same name.
        val differentId = "legacy-live-id"
        val replacement = encodeStoredSubscriptionNode(StoredNode(differentId, "Solo", "vmess")).toByteArray(Charsets.UTF_8)
        val contextData = "$id:nodes".toByteArray(Charsets.UTF_8)
        val prefs = context.crossProcessPreferences("encrypted_subscriptions_v1")
        assertTrue(prefs.edit().putString("subscription.$id.node_metadata_encrypted",
            AndroidKeystoreSecretBox().encrypt(replacement, contextData)).commit())
        val repo = SubscriptionRepository(context)
        val preview = repo.previewCheckpoint(id, pin)
        assertEquals(setOf(differentId), preview.removedNodeIds)
        repo.applyReview(preview.token, true)
        assertEquals(historicalId, store.get(id)?.nodes?.single()?.id)
        val restored = parser.runtimeNodes(store.readPayload(id)).single()
        assertEquals("old.invalid", restored["server"])
        assertEquals("fixture-old-secret", restored["uuid"])
        assertEquals("ws", restored["network"])
    } }

    @Test fun corruptOptionalCheckpointCannotBreakReopenOrOverwriteLiveContent() = isolated { context -> runBlocking {
        val store = SubscriptionSecretStore(context)
        val repo = SubscriptionRepository(context)
        val parser = SubscriptionPayloadParser()
        val source = "https://example.invalid/checkpoint-fixture"
        val historical = "proxies: [{name: Historical, type: socks5, server: 127.0.0.1, port: 1080}]"
        val live = historical.replace("Historical", "Live").replace("1080", "1081")
        val id = store.save("Fixture", source, historical, parser.parse(historical)).id
        store.changeCheckpoint(id, store.checkpointState(id), true)
        val active = store.save("Fixture", source, live, parser.parse(live), id)
        val token = repo.previewCheckpoint(id).token
        // A shape that looks path-like is never used as a path, even during startup cleanup.
        val preferences = context.crossProcessPreferences("encrypted_subscriptions_v1")
        val field = "subscription.$id.checkpoint_generation"
        assertTrue(preferences.edit().putString(field, "../invalid-checkpoint").commit())
        val stale = runCatching { repo.applyReview(token, true) }.exceptionOrNull()
        assertEquals("恢复点已变化，请重新预览", stale?.message)

        val reopened = SubscriptionSecretStore(context)
        assertEquals(live, reopened.readPayload(id))
        assertEquals(active.nodes, reopened.get(id)!!.nodes)
        assertNull(reopened.checkpointState(id).checkpoint)
        assertTrue(runCatching { SubscriptionRepository(context).previewCheckpoint(id) }.isFailure)

        // An unexpected stored type is equally harmless, and a normal save clears that pointer.
        assertTrue(preferences.edit().putInt(field, 42).commit())
        val updated = live.replace("1081", "1082")
        reopened.save("Fixture", source, updated, parser.parse(updated), id)
        assertFalse(context.crossProcessPreferences("encrypted_subscriptions_v1").contains(field))
        assertEquals(active.nodes, reopened.get(id)!!.nodes)
        reopened.changeCheckpoint(id, reopened.checkpointState(id), true)
        assertEquals(reopened.checkpointState(id).generation, reopened.checkpointState(id).checkpoint)
        assertEquals(updated, SubscriptionSecretStore(context).readPayload(id))
    } }

    @Test fun alertsAreOptInDeduplicatedAndRetryWhenPostingIsUnavailable() = isolated { context ->
        val store = SubscriptionSecretStore(context)
        val body = "proxies: [{name: Local, type: socks5, server: 127.0.0.1, port: 1080}]"
        val id = store.save("test", "https://example.invalid/test", body, SubscriptionPayloadParser().parse(body)).id
        store.recordRemoteMetadata(id, SubscriptionUsage(0, 95, 100, null), null)
        store.deliverSourceAlerts(100) { _, _ -> error("disabled") }
        val (epoch, cadence) = store.readCadence(id)
        store.saveSourcePolicy(id, epoch, cadence, cadence, false, true)
        var notices = 0
        store.deliverSourceAlerts(100) { _, _ -> notices++; false }
        store.deliverSourceAlerts(100) { _, _ -> notices++; true }
        store.deliverSourceAlerts(101) { _, _ -> error("duplicate") }
        store.recordRemoteMetadata(id, SubscriptionUsage(0, 1, 100, null), null)
        store.deliverSourceAlerts(110) { _, _ -> error("reset") }
        store.recordRemoteMetadata(id, SubscriptionUsage(0, 99, 100, null), null)
        store.deliverSourceAlerts(110) { _, _ -> notices++; true }
        assertEquals(3, notices)
    }

    @Test fun incompleteCounterReceiptKeepsQuotaAlertWhileExpiryAdvances() = isolated { context ->
        val store = SubscriptionSecretStore(context)
        val body = "proxies: [{name: Local, type: socks5, server: 127.0.0.1, port: 1080}]"
        val id = store.save("test", "https://example.invalid/test", body, SubscriptionPayloadParser().parse(body)).id
        val (epoch,cadence) = store.readCadence(id)
        store.saveSourcePolicy(id,epoch,cadence,cadence,false,true)
        fun poll(at: Long): List<String?> = buildList {
            SubscriptionSecretStore(context).deliverSourceAlerts(at) { source, alert ->
                assertEquals(id,source); add(alert.key); true
            }
        }
        store.recordRemoteMetadata(id,SubscriptionUsage.parse("upload=100;download=0;total=100;expire=500"),null)
        assertEquals(listOf("EXHAUSTED:SOON:500000"),poll(1000))
        store.recordRemoteMetadata(id,SubscriptionUsage.parse("upload=0;total=100;expire=500"),null)
        assertTrue(poll(1000).isEmpty())
        assertEquals(listOf("OK:EXPIRED:500000"),poll(500000))
        store.recordRemoteMetadata(id,SubscriptionUsage.parse("upload=100;download=0;total=100;expire=500"),null)
        assertTrue(poll(500000).isEmpty())
        store.recordRemoteMetadata(id,SubscriptionUsage.parse("upload=0;total=100;expire=800"),null)
        assertEquals(listOf("OK:SOON:800000"),poll(500000))
        store.recordRemoteMetadata(id,SubscriptionUsage.parse("upload=0;download=0;total=100;expire=800"),null)
        assertTrue(poll(500000).isEmpty())
        store.recordRemoteMetadata(id,SubscriptionUsage.parse("upload=100;download=0;total=100;expire=800"),null)
        assertEquals(listOf("EXHAUSTED:NONE:0"),poll(500000))
    }

    @Test fun twoSourcesKeepSeparateThresholdsAcrossReopenAndProviderHeaderGaps() = isolated { context ->
        val store = SubscriptionSecretStore(context)
        val body = "proxies: [{name: Local, type: socks5, server: 127.0.0.1, port: 1080}]"
        fun create(name: String): String {
            val id = store.save(name, "https://example.invalid/$name", body, SubscriptionPayloadParser().parse(body)).id
            val (epoch, cadence) = store.readCadence(id)
            store.saveSourcePolicy(id, epoch, cadence, cadence, false, true)
            return id
        }
        val a = create("alpha")
        val b = create("beta")
        fun poll(at: Long): Map<String, String?> = buildMap {
            SubscriptionSecretStore(context).deliverSourceAlerts(at) { id, alert -> put(id, alert.key); true }
        }
        store.recordRemoteMetadata(a, SubscriptionUsage(0, 95, 100, 500), null)
        store.recordRemoteMetadata(b, SubscriptionUsage(0, 1, 100, 800), null)
        assertEquals(mapOf(a to "LOW:SOON:500000", b to "OK:SOON:800000"), poll(1000))
        store.recordRemoteMetadata(a, SubscriptionUsage(0, 0, 0, null), null)
        store.recordRemoteMetadata(b, SubscriptionUsage(0, 95, 100, 800), null)
        assertEquals(mapOf(b to "LOW:NONE:0"), poll(1000))
        store.recordRemoteMetadata(a, SubscriptionUsage(0, 1, 100, 500), null)
        assertTrue(poll(1000).isEmpty())
        assertEquals(mapOf(a to "OK:EXPIRED:500000"), poll(500000))
        store.recordRemoteMetadata(a, SubscriptionUsage(0, 95, 100, 500), null)
        assertEquals(mapOf(a to "LOW:NONE:0", b to "OK:EXPIRED:800000"), poll(800000))
        assertTrue(poll(800001).isEmpty())
    }

    @Test fun unnamedSourcesKeepIdentityAndUseTheProviderWindowAtBothChecks() = isolated { context ->
        val store = SubscriptionSecretStore(context)
        val repository = SubscriptionRepository(context)
        val body = "proxies: [{name: Unit, type: socks5, server: 192.0.2.4, port: 1080}]"
        val parsed = SubscriptionPayloadParser().parse(body)
        val first = store.save("  ", "https://example.com/a", body, parsed,
            remoteMetadata = SubscriptionRemoteMetadata(null, 2))
        val other = store.save("Named", "https://example.com/b", body, parsed)
        val prefs = context.crossProcessPreferences("encrypted_subscriptions_v1")
        val field = "subscription.${first.id}.name"
        assertEquals("", prefs.getString(field, null))
        val revision = store.readForUpdate(first.id).revision
        val before = store.exportAllForBackup()
        assertEquals(listOf("Named", "未命名订阅"), before.map { it.name })
        assertTrue(prefs.edit().putString(field, "未命名订阅").commit())
        assertEquals(revision, store.readForUpdate(first.id).revision)
        assertEquals(before, store.exportAllForBackup())
        assertEquals("", store.get(first.id)!!.name)
        assertEquals("未命名订阅", store.withRuntimeSnapshot { catalog ->
            catalog.records().single { it.id == first.id }.name
        })
        val item = store.exportForTransfer(setOf(first.id)).single()
        assertEquals("未命名订阅", item.name)
        assertEquals("未命名订阅", store.exportAllForBackup().single { it.id == first.id }.name)
        val legacy = item.copy(id = "")
        val unnamed = legacy.copy(name = "")
        for (incoming in listOf(legacy, unnamed)) {
            assertEquals(listOf(first.id), store.captureTransfer(listOf(incoming)).ids)
            assertEquals(listOf(first.id), store.captureTransfer(listOf(incoming), selectedFile = true).ids)
        }
        assertThrows(IllegalStateException::class.java) { store.captureTransfer(listOf(legacy, unnamed)) }
        val now = first.updatedAtMillis!! + TimeUnit.HOURS.toMillis(2)
        assertEquals(2, store.schedulerHours(24))
        assertTrue(repository.loadScheduledMetadata(now - 1, 24).isEmpty())
        assertEquals(listOf(first.id), repository.loadScheduledMetadata(now, 24).map { it.id })
        assertTrue(store.dueForScheduledRefresh(first.id, now, 24))
        assertFalse(store.dueForScheduledRefresh(other.id, now, 24))
        store.recordRemoteMetadata(first.id, null, 48)
        assertFalse(store.dueForScheduledRefresh(first.id, now, 24))
        assertEquals(24, store.schedulerHours(24))
    }

    @Test fun localCadenceDoesNotOverrideGlobalDisableOrSurviveDeletion() = isolated { context ->
        val store = SubscriptionSecretStore(context)
        val repository = SubscriptionRepository(context)
        val body = "proxies: [{name: Local, type: socks5, server: 127.0.0.1, port: 1080}]"
        val id = store.save("Local", "https://example.invalid/test", body, SubscriptionPayloadParser().parse(body)).id
        val (epoch, before) = store.readCadence(id)
        assertEquals(SourceCadence.INHERIT, before)
        store.saveSourcePolicy(id, epoch, before, SourceCadence.PAUSED, false, false)
        assertThrows(IllegalStateException::class.java) { store.saveSourcePolicy(id, epoch, before, SourceCadence.DAILY, false, false) }
        assertTrue(repository.loadScheduledMetadata(Long.MAX_VALUE, 6).isEmpty())
        store.saveSourcePolicy(id, epoch, SourceCadence.PAUSED, SourceCadence.SIX, false, false)
        assertTrue(repository.loadScheduledMetadata(Long.MAX_VALUE, 0).isEmpty())
        assertEquals(listOf(id), repository.loadScheduledMetadata(Long.MAX_VALUE, 24).map { it.id })
        store.delete(id)
        assertThrows(IllegalStateException::class.java) { store.readCadence(id) }
    }

    @Test fun crossSourceTagsAreEncryptedAtomicAndStableAcrossSameSourceRefresh() = isolated { context ->
        val store = SubscriptionSecretStore(context)
        val parser = SubscriptionPayloadParser()
        val repo = SubscriptionRepository(context)
        val one = "proxies: [{name: First, type: socks5, server: 127.0.0.1, port: 1080}]"
        val two = one.replace("First", "Second")
        val oneSource = "https://fixture-1.invalid/sub"
        val twoSource = "https://fixture-2.invalid/sub"
        val first = store.save("Source A", oneSource, one, parser.parse(one))
        val second = store.save("Source B", twoSource, two, parser.parse(two))
        fun group() = runBlocking { repo.exactNodeReview() }.groups.single()
        fun tag(): Set<String?> = group().map { it.identity!!.label }.toSet()
        val ids = group().map { it.identity!!.nodeId }.toSet()
        val selection = group()
        store.changeReviewTags(selection, "Work note")
        assertEquals(setOf("Work note"), tag())
        assertFalse(File(context.applicationInfo.dataDir, "shared_prefs/encrypted_subscriptions_v1.xml").readText().contains("Work note"))
        assertEquals(one, store.readPayload(first.id))
        assertEquals(two, store.readPayload(second.id))
        assertFalse(store.exportForTransfer(setOf(first.id, second.id)).any { it.payload.contains("Work note") })
        assertFalse(store.exportAllForBackup().any { it.payload.contains("Work note") })
        assertEquals(ids, group().map { it.identity!!.nodeId }.toSet())
        store.changeReviewTags(selection, "Work note", undo = true)
        assertEquals(setOf(null), tag())
        val stale = group()
        store.changeReviewTags(stale, "Keep")
        store.save("Source B", twoSource, two, parser.parse(two), second.id)
        assertThrows(IllegalStateException::class.java) { store.changeReviewTags(stale, "Keep", undo = true) }
        assertEquals(setOf("Keep"), tag())
        val preRestore = group()
        io.weave.client.data.ProfileStorage.restore(context, io.weave.client.data.ProfileStorage.fingerprint(context)) { Unit }
        assertThrows(IllegalStateException::class.java) { store.changeReviewTags(preRestore, null) }
        val reopened = runBlocking { SubscriptionRepository(context).exactNodeReview() }
        assertEquals(listOf("Keep", "Keep"), reopened.groups.single().map { it.identity!!.label })
        store.save("Source B", "https://fixture-3.invalid/sub", two, parser.parse(two), second.id)
        assertEquals(setOf("Keep", null), tag())
        store.delete(first.id)
        assertTrue(runBlocking { repo.exactNodeReview() }.groups.isEmpty())
    }

    @Test fun staleBatchTagUndoCannotOverwriteALaterIdenticalLabel() = isolated { context ->
        val parser = SubscriptionPayloadParser()
        val writer = SubscriptionSecretStore(context)
        val other = SubscriptionSecretStore(context)
        val repo = SubscriptionRepository(context)
        for (name in listOf("A", "B")) {
            val body = "proxies: [{name: $name, type: socks5, server: 127.0.0.1, port: 1080}]"
            writer.save(name, "https://fixture-$name.invalid/sub", body, parser.parse(body))
        }
        fun group() = runBlocking { repo.exactNodeReview() }.groups.single()
        val initial = group()
        writer.changeReviewTags(initial, "Keep")
        other.changeReviewTags(group(), null)
        // Even a pre-edit from the unlabelled state must not be reusable after a round trip.
        assertThrows(IllegalStateException::class.java) { writer.changeReviewTags(initial, "Stale") }
        val lastEdit = group()
        other.changeReviewTags(lastEdit, "Keep")
        assertThrows(IllegalStateException::class.java) { writer.changeReviewTags(initial, "Keep", undo = true) }
        assertEquals(listOf("Keep", "Keep"), group().map { it.identity!!.label })
        other.changeReviewTags(lastEdit, "Keep", undo = true)
        assertTrue(group().all { it.identity!!.label == null })
    }

    @Test fun batchManualRenamePreservesIdsSecretsAndRejectsStaleRowsAtomically() = isolated { ctx ->
        val repo = SubscriptionRepository(ctx)
        val store = SubscriptionSecretStore(ctx)
        runBlocking {
            val a = repo.createManualSocks(ManualSocksNode("A", "localhost", "1080", "local", "fixture-only"))
            val b = repo.createManualSocks(ManualSocksNode("B", "localhost", "1081", "", ""))
            val initial = repo.manualBatchRows()
            val ids = initial.associate { it.sourceId to it.nodeId }
            val before = listOf(a.id,b.id).associateWith { store.readPayload(it) }
            repo.editManualBatch(initial, null, true, "Home")
            assertEquals(before, listOf(a.id,b.id).associateWith { store.readPayload(it) })
            assertTrue(runCatching { repo.editManualBatch(initial, "Stale", false, null) }.isFailure)
            repo.editManualBatch(repo.manualBatchRows(), "Desk", true, "Work")
            val changed = repo.manualBatchRows()
            assertEquals(ids, changed.associate { it.sourceId to it.nodeId })
            assertEquals(listOf("Desk 01","Desk 02"), changed.map { it.name })
            assertEquals(listOf("Work","Work"), changed.map { it.label })
            for (id in ids.keys) {
                val original = ManualSocksNode.singleEntry(ClashYamlCodec.read(before.getValue(id)))
                val result = ManualSocksNode.singleEntry(ClashYamlCodec.read(store.readPayload(id)))
                assertEquals(original - "name", result - "name")
                assertEquals(ids[id], repo.loadNodes(id).single().id)
            }
            repo.editManualBatch(changed.filter { it.sourceId == b.id }, null, true, "New")
            assertTrue(runCatching { repo.editManualBatch(changed, "Race", true, null) }.isFailure)
            assertEquals(listOf("Desk 01","Desk 02"), repo.manualBatchRows().map { it.name })
            assertEquals(listOf("Work","New"), repo.manualBatchRows().map { it.label })
        }
    }

    @Test fun cancellationBeforeStoreCommitLeavesImportAndRenameUnchanged() = isolated { context ->
        val store = SubscriptionSecretStore(context)
        val body = "proxies: [{name: Fixture, type: socks5, server: 127.0.0.1, port: 1080}]"
        val parsed = SubscriptionPayloadParser().parse(body)
        val cancelled = kotlinx.coroutines.Job().apply { cancel() }
        assertThrows(java.util.concurrent.CancellationException::class.java) {
            store.save("Unused", "inline://fixture", body, parsed, coroutine = cancelled)
        }
        assertTrue(store.list().isEmpty())
        val original = store.save("Kept", "inline://fixture", body, parsed)
        assertThrows(java.util.concurrent.CancellationException::class.java) {
            store.rename(original.id, "Not committed", cancelled)
        }
        assertEquals("Kept", SubscriptionSecretStore(context).get(original.id)?.name)
        assertEquals(body, store.readPayload(original.id))
    }

    @Test fun reviewedUpdateCannotOverwriteANewerSavedPayload() = isolated { context ->
        val store = SubscriptionSecretStore(context)
        val parser = SubscriptionPayloadParser()
        val original = "proxies: [{name: Local, type: socks5, server: 127.0.0.1, port: 1080}]"
        val newer = original.replace("1080", "1081")
        val candidate = original.replace("1080", "1082")
        val record = store.save("test", "inline://test", original, parser.parse(original))
        val staleRevision = subscriptionRevision(record, original, "inline://test")
        store.save("test", "inline://test", newer, parser.parse(newer), record.id)
        val counts = SubscriptionImportCounts(1, 0, 0, 1)
        assertThrows(IllegalStateException::class.java) {
            store.saveReviewed(record.id, staleRevision, "test", "inline://test", candidate, parser.parse(candidate), counts)
        }
        assertEquals(newer, store.readPayload(record.id))
        val freshRevision = subscriptionRevision(store.get(record.id)!!, newer, "inline://test")
        store.saveReviewed(record.id, freshRevision, "test", "inline://test", candidate, parser.parse(candidate), counts)
        assertEquals(candidate, store.readPayload(record.id))
    }

    @Test fun constructingASecondStoreCannotDeleteAnUncommittedPayload() = isolated { context ->
        val writingMetadata = CountDownLatch(1)
        val finishWrite = CountDownLatch(1)
        val delegate = AndroidKeystoreSecretBox()
        val secretBox = object : SecretBox by delegate {
            override fun encrypt(plaintext: ByteArray, associatedData: ByteArray): String {
                if (associatedData.toString(Charsets.UTF_8).endsWith(":nodes")) {
                    writingMetadata.countDown()
                    check(finishWrite.await(5, TimeUnit.SECONDS))
                }
                return delegate.encrypt(plaintext, associatedData)
            }
        }
        val store = SubscriptionSecretStore(context, secretBox)
        val payload = "proxies: [{name: Local, type: socks5, server: 127.0.0.1, port: 1080}]"
        val pool = Executors.newFixedThreadPool(2)
        try {
            val save = pool.submit<StoredSubscription> {
                store.save("test", "inline://test", payload, SubscriptionPayloadParser().parse(payload))
            }
            assertTrue(writingMetadata.await(5, TimeUnit.SECONDS))
            val constructing = CountDownLatch(1)
            val read = pool.submit<SubscriptionSecretStore> {
                constructing.countDown()
                SubscriptionSecretStore(context)
            }
            assertTrue(constructing.await(5, TimeUnit.SECONDS))
            // Let the second constructor attempt cleanup while save is paused before commit.
            Thread.sleep(200)
            finishWrite.countDown()
            val record = save.get(5, TimeUnit.SECONDS)
            val reopened = read.get(5, TimeUnit.SECONDS)
            assertTrue(reopened.get(record.id)!!.hasPayload)
            assertEquals(payload, reopened.readPayload(record.id))
            assertEquals(record.nodes, reopened.get(record.id)!!.nodes)
        } finally {
            finishWrite.countDown()
            pool.shutdownNow()
        }
    }

    @Test fun startupReusesOneAuthenticatedIndexButLaterReadsStillAuthenticate() = isolated { context ->
        val box = countingStartupIndexBox()
        val payload = "proxies: [{name: 日常, type: socks5, server: 127.0.0.1, port: 1080}]"
        val input = SubscriptionSecretStore(context, box).save("Catalog", "inline://test", payload,
            SubscriptionPayloadParser().parse(payload))
        box.nodeReads = 0
        val reopened = withValidatedStartupSubscriptionIndexes {
            SubscriptionSecretStore(context, box).also { store ->
                assertEquals(listOf(input to false), store.listWithRemoteStatus(includeNodes = true))
                assertEquals(1, box.nodeReads)
            }
        }
        assertEquals(listOf(input to false), reopened.listWithRemoteStatus(includeNodes = true))
        assertEquals(2, box.nodeReads)
    }

    @Test fun startupCatalogRejectsAReplacedEncryptedIndexInTheSameScope() = isolated { context ->
        val box = countingStartupIndexBox()
        val before = "proxies: [{name: Before, type: socks5, server: 127.0.0.1, port: 1080}]"
        val after = before.replace("Before", "After")
        val original = SubscriptionSecretStore(context, box).save("Fixture", "inline://test", before,
            SubscriptionPayloadParser().parse(before))
        withValidatedStartupSubscriptionIndexes {
            val store = SubscriptionSecretStore(context, box)
            store.save("Fixture", "inline://test", after, SubscriptionPayloadParser().parse(after), original.id)
            assertEquals("After", store.listWithRemoteStatus(includeNodes = true).single().first.nodes.single().name)
        }
    }

    @Test fun startupCatalogStillRepairsCorruptCurrentIndexAndRetainsPayload() = isolated { context ->
        val box = countingStartupIndexBox()
        val payload = "proxies: [{name: Kept, type: socks5, server: 127.0.0.1, port: 1080}]"
        val saved = SubscriptionSecretStore(context, box).save("Fixture", "inline://test", payload,
            SubscriptionPayloadParser().parse(payload))
        assertTrue(context.crossProcessPreferences("encrypted_subscriptions_v1").edit()
            .putString("subscription.${saved.id}.node_metadata_encrypted", "unreadable")
            .commit())
        withValidatedStartupSubscriptionIndexes {
            val reopened = SubscriptionSecretStore(context, box)
            assertEquals(saved.nodes, reopened.listWithRemoteStatus(includeNodes = true).single().first.nodes)
            assertEquals(payload, reopened.readPayload(saved.id))
        }
    }

    private class StartupIndexCountingBox(private val delegate: SecretBox) : SecretBox by delegate {
        var nodeReads = 0
        override fun decrypt(envelope: String, associatedData: ByteArray): ByteArray {
            if (associatedData.toString(Charsets.UTF_8).endsWith(":nodes")) nodeReads++
            return delegate.decrypt(envelope, associatedData)
        }
    }

    private fun countingStartupIndexBox() = StartupIndexCountingBox(AndroidKeystoreSecretBox())

    @Test fun sameLengthMiddleIndexCorruptionCannotReuseAuthenticationMemo() = isolated { context ->
        val box = countingStartupIndexBox()
        val payload = buildString {
            appendLine("proxies:")
            repeat(8) { index ->
                appendLine("- name: Fixture-$index")
                appendLine("  type: socks5")
                appendLine("  server: 127.0.0.1")
                appendLine("  port: 1080")
            }
        }
        val saved = SubscriptionSecretStore(context, box).save("Synthetic", "inline://fixture", payload,
            SubscriptionPayloadParser().parse(payload))
        // A normal construction (not the startup scope) remembers the verified index.
        val cached = SubscriptionSecretStore(context, box)
        assertEquals(saved.nodes, cached.get(saved.id)?.nodes)
        val field = "subscription.${saved.id}.node_metadata_encrypted"
        val prefs = context.crossProcessPreferences("encrypted_subscriptions_v1")
        val valid = requireNotNull(prefs.getString(field, null))
        assertTrue(valid.length > 128)
        val at = valid.length / 2
        val replacement = if (valid[at] == 'A') 'B' else 'A'
        val damaged = valid.substring(0, at) + replacement + valid.substring(at + 1)
        assertEquals(valid.length, damaged.length)
        assertEquals(valid.take(64), damaged.take(64))
        assertEquals(valid.takeLast(64), damaged.takeLast(64))
        assertNotEquals(valid, damaged)
        assertTrue(prefs.edit().putString(field, damaged).commit())
        val reopened = SubscriptionSecretStore(context, box)
        assertEquals(saved.nodes, reopened.get(saved.id)?.nodes)
        assertEquals(payload, reopened.readPayload(saved.id))
        assertNotEquals(damaged, context.crossProcessPreferences("encrypted_subscriptions_v1").getString(field, null))
    }

    @Test fun brokenNodeIndexIsRebuiltFromRetainedEncryptedPayload() = isolated { context ->
        val store = SubscriptionSecretStore(context)
        val payload = "proxies: [{name: Local, type: socks5, server: 127.0.0.1, port: 1080}]"
        val original = store.save("test", "inline://test", payload, SubscriptionPayloadParser().parse(payload))
        context.crossProcessPreferences("encrypted_subscriptions_v1").edit()
            .putString("subscription.${original.id}.node_metadata_encrypted", "broken index")
            .commit()
        val reopened = SubscriptionSecretStore(context)
        assertEquals(original.nodes, reopened.get(original.id)!!.nodes)
        assertEquals(payload, reopened.readPayload(original.id))
    }
    @Test fun multiSubscriptionBatchPublishesAllEncryptedRecordsTogether() = isolated { context ->
        val store = SubscriptionSecretStore(context)
        val parser = SubscriptionPayloadParser()
        val payload = "proxies: [{name: synthetic-private-node, type: socks5, server: example.test, port: 1080, password: synthetic-secret}]"
        val counts = SubscriptionImportCounts(1, 0, 0, 1)
        val saved = store.saveNewBatch(listOf("First", "Second").map {
            NewSubscriptionBatchEntry(it, "https://example.test/?token=synthetic-token", payload, parser.parse(payload), counts)
        })
        assertEquals(2, saved.size)
        val reopened = SubscriptionSecretStore(context)
        assertEquals(saved.map { it.id }.toSet(), reopened.list().map { it.id }.toSet())
        saved.forEach {
            assertEquals(payload, reopened.readPayload(it.id))
            assertEquals(counts, reopened.importCounts(it.id))
        }
        assertFalse(context.noBackupFilesDir.walkTopDown().filter(File::isFile).any {
            runCatching { it.readText().contains("synthetic-secret") || it.readText().contains("synthetic-token") }.getOrDefault(false)
        })
        val metadata = context.crossProcessPreferences("encrypted_subscriptions_v1").all.toString()
        assertFalse(metadata.contains("synthetic-secret")); assertFalse(metadata.contains("synthetic-private-node"))
    }

    @Test fun failedSecondBatchEntryRemovesStagedFilesAndPreservesExistingRecord() = isolated { context ->
        val delegate = AndroidKeystoreSecretBox()
        var writes = 0
        var failAt = Int.MAX_VALUE
        val failing = object : SecretBox by delegate {
            override fun encrypt(plaintext: ByteArray, associatedData: ByteArray): String {
                if (++writes == failAt) error("Synthetic encryption failure")
                return delegate.encrypt(plaintext, associatedData)
            }
        }
        val store = SubscriptionSecretStore(context, failing)
        val parser = SubscriptionPayloadParser()
        val payload = "proxies: [{name: fixture, type: socks5, server: example.test, port: 1080}]"
        val existing = store.save("Existing", "local://fixture", payload, parser.parse(payload))
        val before = context.noBackupFilesDir.walkTopDown().filter(File::isFile).map { it.relativeTo(context.noBackupFilesDir).path }.toSet()
        failAt = writes + 4 // first item staged after its three encryptions; second item fails before publication
        val counts = SubscriptionImportCounts(1, 0, 0, 1)
        assertThrows(IllegalStateException::class.java) {
            store.saveNewBatch(listOf("First", "Second").map { NewSubscriptionBatchEntry(it, "local://fixture", payload, parser.parse(payload), counts) })
        }
        assertEquals(listOf(existing.id), store.list().map { it.id })
        assertEquals(payload, store.readPayload(existing.id))
        assertEquals(before, context.noBackupFilesDir.walkTopDown().filter(File::isFile).map { it.relativeTo(context.noBackupFilesDir).path }.toSet())
        assertEquals(listOf(existing.id), SubscriptionSecretStore(context).list().map { it.id })
    }

    @Test fun failedAtomicIndexWritePublishesNoPartialBatchAndPreservesOldDiskRecord() = isolated { context ->
        val store = SubscriptionSecretStore(context)
        val parser = SubscriptionPayloadParser()
        val payload = "proxies: [{name: fixture, type: socks5, server: example.test, port: 1080}]"
        val old = store.save("Existing", "local://fixture", payload, parser.parse(payload))
        val blocker = File(context.applicationInfo.dataDir, "shared_prefs/encrypted_subscriptions_v1.xml.new")
        check(blocker.mkdir())
        File(blocker, "block-empty-directory-cleanup").writeText("synthetic fault") // keep .new unremovable
        val counts = SubscriptionImportCounts(1, 0, 0, 1)
        try {
            assertTrue(runCatching { store.saveNewBatch(listOf("First", "Second").map {
                NewSubscriptionBatchEntry(it, "local://fixture", payload, parser.parse(payload), counts)
            }) }.isFailure)
            assertEquals(listOf(old.id), store.list().map { it.id })
            assertEquals(payload, store.readPayload(old.id))
            val payloads = File(context.noBackupFilesDir, "subscriptions").listFiles().orEmpty().filter { it.extension == "enc" }
            assertEquals(1, payloads.size)
        } finally { blocker.deleteRecursively() }
        assertEquals(listOf(old.id), SubscriptionSecretStore(context).list().map { it.id })
    }

    @Test fun reviewedPayloadAndQuotaStayAtTheOldRevisionWhenIndexCommitFails() = isolated { context ->
        val store = SubscriptionSecretStore(context)
        val parser = SubscriptionPayloadParser()
        val payload = "proxies: [{name: fixture, type: socks5, server: example.test, port: 1080}]"
        val originalMetadata = SubscriptionRemoteMetadata(SubscriptionUsage(1, 2, 100, null), 24)
        val replacementMetadata = SubscriptionRemoteMetadata(SubscriptionUsage(10, 20, 1000, null), 12)
        val old = store.save("Existing", "https://fixture.invalid/old", payload, parser.parse(payload), remoteMetadata = originalMetadata)
        val snapshot = store.readForUpdate(old.id)
        val candidate = payload.replace("1080", "1081")
        val blocker = File(context.applicationInfo.dataDir, "shared_prefs/encrypted_subscriptions_v1.xml.new")
        check(blocker.mkdir())
        File(blocker, "keep-nonempty").writeText("synthetic fault")
        try {
            assertTrue(runCatching {
                store.saveReviewed(old.id, snapshot.revision, "Changed", "https://fixture.invalid/new", candidate,
                    parser.parse(candidate), SubscriptionImportCounts(1, 0, 0, 1), replacementMetadata)
            }.isFailure)
            assertEquals(snapshot.revision, store.readForUpdate(old.id).revision)
            assertEquals(payload, store.readPayload(old.id))
            assertEquals(originalMetadata.usage, store.get(old.id)!!.usage)
            assertEquals(24, store.get(old.id)!!.updateIntervalHours)
        } finally { blocker.deleteRecursively() }
        val reopened = SubscriptionSecretStore(context)
        assertEquals(snapshot.revision, reopened.readForUpdate(old.id).revision)
        val updated = reopened.saveReviewed(old.id, snapshot.revision, "Changed", "https://fixture.invalid/new", candidate,
            parser.parse(candidate), SubscriptionImportCounts(1, 0, 0, 1), replacementMetadata)
        assertEquals(replacementMetadata.usage, updated.usage)
        assertEquals(12, updated.updateIntervalHours)
        assertEquals(candidate, reopened.readPayload(old.id))
    }

    @Test fun failedDeleteKeepsTheOldPayloadReadable() = isolated { context ->
        val store = SubscriptionSecretStore(context)
        val payload = "proxies: [{name: fixture, type: socks5, server: example.test, port: 1080}]"
        val old = store.save("Existing", "local://fixture", payload, SubscriptionPayloadParser().parse(payload))
        val blocker = File(context.applicationInfo.dataDir, "shared_prefs/encrypted_subscriptions_v1.xml.new")
        check(blocker.mkdir()); File(blocker, "keep-nonempty").writeText("synthetic fault")
        try {
            assertTrue(runCatching { store.delete(old.id) }.isFailure)
            assertEquals(payload, store.readPayload(old.id))
            assertEquals(old, store.get(old.id))
        } finally { blocker.deleteRecursively() }
        assertEquals(payload, SubscriptionSecretStore(context).readPayload(old.id))
        assertEquals(old, store.delete(old.id))
        assertTrue(store.list().isEmpty())
        assertTrue(File(context.noBackupFilesDir, "subscriptions").listFiles()!!.isEmpty())
    }

    @Test fun constructorRecoversALegacyDeleteInterruptedBeforeIndexCommit() = isolated { context ->
        val store = SubscriptionSecretStore(context)
        val payload = "proxies: [{name: fixture, type: socks5, server: example.test, port: 1080}]"
        val old = store.save("Existing", "local://fixture", payload, SubscriptionPayloadParser().parse(payload))
        val directory = File(context.noBackupFilesDir, "subscriptions")
        val current = directory.listFiles()!!.single { it.extension == "enc" }
        val staged = File(directory, "${old.id}.deleted")
        check(current.renameTo(staged))
        val reopened = SubscriptionSecretStore(context)
        assertEquals(payload, reopened.readPayload(old.id))
        assertEquals(old, reopened.get(old.id))
        assertFalse(staged.exists())
    }

    @Test fun missingIndexCannotDiscardALegacyDeleteTombstone() = isolated { context ->
        val store = SubscriptionSecretStore(context)
        val payload = "proxies: [{name: fixture, type: socks5, server: example.test, port: 1080}]"
        val old = store.save("Existing", "local://fixture", payload, SubscriptionPayloadParser().parse(payload))
        val directory = File(context.noBackupFilesDir, "subscriptions")
        val current = directory.listFiles()!!.single { it.extension == "enc" }
        val staged = File(directory, "${old.id}.deleted")
        check(current.renameTo(staged))
        val encrypted = staged.readText()
        check(File(context.applicationInfo.dataDir, "shared_prefs/encrypted_subscriptions_v1.xml").delete())
        assertTrue(runCatching { SubscriptionSecretStore(context) }.isFailure)
        assertEquals(encrypted, staged.readText())
    }

    @Test fun committedLegacyDeletionDoesNotReappearDuringRecovery() = isolated { context ->
        val store = SubscriptionSecretStore(context)
        val payload = "proxies: [{name: fixture, type: socks5, server: example.test, port: 1080}]"
        val old = store.save("Existing", "local://fixture", payload, SubscriptionPayloadParser().parse(payload))
        val directory = File(context.noBackupFilesDir, "subscriptions")
        val encrypted = directory.listFiles()!!.single { it.extension == "enc" }.readText()
        store.delete(old.id)
        val tombstone = File(directory, "${old.id}.deleted")
        tombstone.writeText(encrypted)
        assertTrue(SubscriptionSecretStore(context).list().isEmpty())
        assertFalse(tombstone.exists())
    }

}
