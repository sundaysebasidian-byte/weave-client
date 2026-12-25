package io.weave.client.transfer

import android.content.Context
import android.content.ContextWrapper
import android.content.pm.ApplicationInfo
import androidx.test.platform.app.InstrumentationRegistry
import io.weave.client.core.engine.ConfigOverrideStore
import io.weave.client.core.engine.MihomoConfigAssembler
import io.weave.client.data.AppRouteStore
import io.weave.client.data.ProfileStorage
import io.weave.client.data.RuntimeSettingsStore
import io.weave.client.data.crossProcessPreferences
import io.weave.client.domain.RoutingMode
import io.weave.client.domain.RouteTarget
import io.weave.client.domain.RouteKind
import io.weave.client.policy.*
import io.weave.client.routing.*
import io.weave.client.subscription.*
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.security.MessageDigest
import java.util.UUID

/** Real Keystore/files in a disposable data root; no network, VPN or system settings. */
class BackupRestoreIntegrationTest {
    private class Fixture(val context: Context) {
        val store = SubscriptionSecretStore(context)
        val repository = SubscriptionRepository(context, store = store)
        val backup = WeaveBackup(context, repository)
        val rules = RemoteRuleSetStore(context)
        val old = store.save("Original", "local://file", payload(), SubscriptionPayloadParser().parse(payload()))
        val group = CustomProxyGroup(name = "Original group", members = listOf(NodeRef(old.id, old.nodes.single().id)))
        val rule = LocalRouteRule(type = LocalRuleType.DOMAIN, value = "old.example", action = LocalRuleAction.REJECT)
        init {
            CustomProxyGroupStore(context).save(listOf(group))
            LocalRouteRuleStore(context).save(listOf(rule))
            RuntimeSettingsStore(context).setRoutingMode(RoutingMode.RULE)
        }
        fun entries(id: String = old.id) = mutableMapOf(
            "manifest.json" to """{"format":"weave-backup","version":1,"createdAt":1}""",
            "subscriptions.json" to JSONArray().put(JSONObject().put("id", id).put("name", "Updated")
                .put("source", "local://file").put("payload", payload(1081))).toString(),
            "custom-groups.json" to "[]", "local-rules.json" to "[]", "rule-sets.json" to "[]", "routes.json" to "[]",
            "settings.json" to """{"routingMode":"DIRECT","customDns":"","defaultTarget":null}""",
        )
        fun fingerprint(): Map<String, String> = context.noBackupFilesDir.walkTopDown().filter { it.isFile }
            .filterNot { it.name.endsWith(".lock") || "profile-restore." in it.relativeTo(context.noBackupFilesDir).path }
            .associate { it.relativeTo(context.noBackupFilesDir).path to
                MessageDigest.getInstance("SHA-256").digest(it.readBytes()).joinToString("") { byte -> "%02x".format(byte) } }
    }

    private fun isolated(block: (Fixture) -> Unit) {
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        val root = Files.createTempDirectory(app.cacheDir.toPath(), "backup-test-").toFile()
        val context = object : ContextWrapper(app) {
            override fun getApplicationContext(): Context = this
            override fun getNoBackupFilesDir(): File = root
            override fun getApplicationInfo() = ApplicationInfo(app.applicationInfo).apply { dataDir = root.absolutePath }
        }
        try { block(Fixture(context)) } finally { root.deleteRecursively() }
    }

    @Test fun subscriptionSettingsRoundTripWithoutRetryConsentOrExtraDefaultFields() = isolated { f -> runBlocking {
        val body = "proxies: [{name: Test, type: socks5, server: 192.0.2.11, port: 1080}]"
        val source = "https://example.com/a"
        val id = f.store.save("Remote", source, body, SubscriptionPayloadParser().parse(body)).id
        fun cadence(next: SourceCadence) {
            val (epoch, old) = f.store.readCadence(id)
            f.store.saveSourcePolicy(id, epoch, old, next, false, false)
        }
        val password = "fixture backup password".toCharArray()
        val plain = f.backup.exportEntries().getValue("subscriptions.json")
        val legacy = JSONArray().apply {
            f.store.exportAllForBackup().forEach {
                put(JSONObject().put("id", it.id).put("name", it.name).put("source", it.source).put("payload", it.payload))
            }
        }
        assertEquals(legacy.toString(), plain)
        val digest = f.backup.changedSnapshot(password, null).first
        f.store.saveOptions(id, f.store.optionsEditor(id), SubscriptionOptions(retryViaProxy = true))
        cadence(SourceCadence.INHERIT)
        assertEquals(plain, f.backup.exportEntries().getValue("subscriptions.json"))
        assertNull(f.backup.changedSnapshot(password, digest).second)

        val custom = SubscriptionOptions("Fixture/1", true, listOf("剩余流量", "Traffic"))
        f.store.saveOptions(id, f.store.optionsEditor(id), custom)
        cadence(SourceCadence.PAUSED)
        val bytes = requireNotNull(f.backup.changedSnapshot(password, digest).second)
        val entries = BackupCodec.decrypt(bytes, password)
        val rows = JSONArray(entries.getValue("subscriptions.json"))
        val remote = (0 until rows.length()).map(rows::getJSONObject).single { it.getString("id") == id }
        assertEquals(custom.userAgent, remote.getString("userAgent"))
        assertEquals("PAUSED", remote.getString("cadence"))
        assertEquals(2, remote.getJSONArray("hiddenWords").length())
        assertFalse(remote.has("retryViaProxy"))
        assertEquals(7, remote.length())
        val lanBefore = f.store.exportForTransfer(setOf(id)).single()
        assertEquals(body, lanBefore.payload)
        assertEquals(source, lanBefore.source)
        f.store.delete(id)
        f.backup.restore(entries)
        val reopened = SubscriptionSecretStore(f.context)
        assertEquals(custom.copy(retryViaProxy = false), reopened.optionsEditor(id).options)
        assertEquals(SourceCadence.PAUSED, reopened.readCadence(id).second)
        assertEquals(SubscriptionOptions.DEFAULT, reopened.optionsEditor(f.old.id).options)

        // The same ID merges only fields supplied by the snapshot. Consent is always local.
        val local = SubscriptionOptions("Local/2", true, listOf("Local"))
        reopened.saveOptions(id, reopened.optionsEditor(id), local)
        cadence(SourceCadence.DAILY)
        remote.remove("userAgent")
        remote.remove("cadence")
        remote.put("retryViaProxy", true)
        val partial = entries + ("subscriptions.json" to rows.toString())
        f.backup.restore(f.backup.prepareRestore(partial), WeaveBackup.Scope.ROUTES)
        assertEquals(local, reopened.optionsEditor(id).options)
        f.backup.restore(partial)
        assertEquals(SubscriptionOptions("Local/2", false, custom.hiddenWords), reopened.optionsEditor(id).options)
        assertEquals(SourceCadence.DAILY, reopened.readCadence(id).second)
        reopened.saveOptions(id, reopened.optionsEditor(id), local)
        f.backup.restore(entries + ("subscriptions.json" to plain))
        assertEquals(local.copy(retryViaProxy = false), reopened.optionsEditor(id).options)
        assertEquals(SourceCadence.DAILY, reopened.readCadence(id).second)
    } }

    @Test fun invalidSubscriptionSettingsNeverReachTheRestoreTransaction() = isolated { f ->
        val entries = f.entries()
        val before = f.fingerprint()
        for ((key, value) in listOf("userAgent" to "test\r\nheader", "userAgent" to 42, "cadence" to "UNKNOWN",
            "hiddenWords" to JSONArray().put(1), "hiddenWords" to JSONArray().put("x".repeat(49)))) {
            val items = JSONArray(entries.getValue("subscriptions.json"))
            items.getJSONObject(0).put(key, value)
            val failure = assertThrows(BackupException::class.java) {
                f.backup.preview(entries + ("subscriptions.json" to items.toString()))
            }
            assertEquals("无法读取此订阅设置", failure.message)
        }
        assertEquals(before, f.fingerprint())
    }

    @Test fun manualOrderSurvivesBackupWithoutChangingVersionOrLegacyFields() = isolated { f -> runBlocking {
        val body = "proxies: [{name: Test, type: socks5, server: 192.0.2.7, port: 1080}]"
        val second = f.store.save("Z", "https://example.com/z", body, SubscriptionPayloadParser().parse(body))
        val ids = listOf(second.id, f.old.id)
        f.store.saveOrder(ids)
        val entries = f.backup.exportEntries()
        assertEquals(2, JSONObject(entries.getValue("manifest.json")).getInt("version"))
        val exported = JSONArray(entries.getValue("subscriptions.json"))
        assertEquals(second.id, exported.getJSONObject(0).getString("id"))
        assertEquals(body, exported.getJSONObject(0).getString("payload"))
        assertEquals("https://example.com/z", exported.getJSONObject(0).getString("source"))
        f.store.saveOrder(ids.reversed())
        f.backup.restore(entries)
        assertEquals(ids, f.store.exportAllForBackup().map { it.id })
        assertFalse(f.store.exportForTransfer(ids.toSet()).any { it.payload.contains("manualOrder") })
    } }

    @Test fun undoRestoresRoutesGroupsFavoritesAndRefusesStaleProfile() = isolated { f ->
        val owner = GroupProfileStore(f.context, f.repository)
        val settings = RuntimeSettingsStore(f.context)
        val key = f.old.id + "/" + f.old.nodes.single().id
        settings.setFavoriteNodeIds(setOf(key))
        val target = RouteTarget(RouteKind.FIXED, "", f.old.id, f.old.nodes.single().id)
        settings.setDefaultRouteTarget(target)
        val route = io.weave.client.domain.AppRoute("com.example.app", "Example", "E", target, 0L)
        AppRouteStore(f.context).save(listOf(route))
        val beforeDelete = f.store.readForUpdate(f.old.id)
        val removal = owner.deleteSubscription(owner.read().epoch, f.old.id)
        assertTrue(File(f.context.noBackupFilesDir, "subscriptions").listFiles()!!.none { it.extension == "enc" })
        assertTrue(settings.favoriteNodeIds().isEmpty())
        val (restored, favorites) = owner.undoDelete(removal.undo)
        assertEquals(setOf(key), favorites)
        assertNotEquals(beforeDelete.revision, f.store.readForUpdate(f.old.id).revision)
        assertEquals(f.group.id, restored.groups.single().id)
        assertEquals(target, settings.defaultRouteTarget())
        assertEquals(route, AppRouteStore(f.context).load().single())
        assertEquals(f.old.id, restored.subscriptions.single().id)
        val stale = owner.deleteSubscription(restored.epoch, f.old.id)
        ProfileStorage.restore(f.context, ProfileStorage.fingerprint(f.context)) { Unit }
        assertTrue(runCatching { owner.undoDelete(stale.undo) }.isFailure)
        assertNull(f.store.get(f.old.id))
    }

    @Test fun unnamedSourcesKeepTheirIdentityAndWebDavDigestAcrossRestore() = isolated { f -> runBlocking {
        val body = payload(1082)
        val saved = f.store.save("", "https://example.com/sub", body, SubscriptionPayloadParser().parse(body))
        // The fixture writes hand-formatted YAML. Use the same canonical payloads as a real import.
        f.backup.restore(f.backup.exportEntries())
        val before = f.store.exportAllForBackup()
        val passphrase = "fixture backup password".toCharArray()
        val (digest, bytes) = f.backup.changedSnapshot(passphrase, null)
        val entries = BackupCodec.decrypt(requireNotNull(bytes), passphrase)
        val rows = JSONArray(entries.getValue("subscriptions.json"))
        assertEquals(2, rows.length())
        assertEquals("Original", rows.getJSONObject(0).getString("name"))
        val row = rows.getJSONObject(1)
        assertEquals(saved.id, row.getString("id"))
        assertEquals("未命名订阅", row.getString("name"))
        for (name in listOf("未命名订阅", "")) {
            row.put("name", name)
            val plan = f.backup.prepareRestore(entries + ("subscriptions.json" to rows.toString()))
            assertEquals("", plan.content.subscriptions.single { it.id == saved.id }.name)
            f.backup.restore(plan)
            assertEquals("", f.store.get(saved.id)!!.name)
            assertEquals(before, f.store.exportAllForBackup())
            val (after, upload) = f.backup.changedSnapshot(passphrase, digest)
            assertEquals(digest, after)
            assertNull(upload)
        }
    } }

    @Test fun laterRuleSetFailurePreservesEveryOriginalByte() = isolated { f -> runBlocking {
        repeat(RuleSetParser.MAX_SETS) { index ->
            f.rules.restore(RemoteRuleSet(name = "Old $index", url = "https://rules.example/list", behavior = RuleSetBehavior.DOMAIN,
                action = LocalRuleAction.REJECT), listOf("old$index.example"))
        }
        val entries = f.entries().apply { put("rule-sets.json", JSONArray().put(JSONObject().put("id", UUID.randomUUID().toString())
            .put("name", "New rules").put("url", "https://rules.example/new").put("behavior", "DOMAIN").put("action", "REJECT")
            .put("enabled", true).put("entries", JSONArray().put("new.example"))).toString()) }
        val before = f.fingerprint()
        val failure = runCatching { f.backup.restore(entries) }.exceptionOrNull()
        assertTrue(failure?.message.orEmpty().contains("最多添加"))
        assertEquals(before, f.fingerprint())
        assertEquals(f.old, f.store.get(f.old.id))
    } }

    @Test fun malformedRouteFailsWithoutApplyingEarlierCategories() = isolated { f -> runBlocking {
        val before = f.fingerprint()
        val entries = f.entries().apply { put("routes.json", """[{"package":"example.app","name":"Example","target":{"kind":"UNKNOWN"}}]""") }
        assertTrue(runCatching { f.backup.restore(entries) }.isFailure)
        assertEquals(before, f.fingerprint())
        checkCaseSensitiveRouteIdentity(f)
    } }

    // Exercise both sides of the route-validation contract in the same disposable fixture.
    private suspend fun checkCaseSensitiveRouteIdentity(f: Fixture) {
        val routes = AppRouteStore(f.context)
        val original = listOf(
            io.weave.client.domain.AppRoute("example.app", "Example lower", "E", RouteTarget(RouteKind.DIRECT, "Direct"), 0L),
            io.weave.client.domain.AppRoute("example.App", "Example upper", "E", RouteTarget(RouteKind.BLOCK, "Block"), 0L),
        )
        routes.save(original)
        assertEquals(original, routes.load())
        val password = "fixture backup password".toCharArray()
        val entries = BackupCodec.decrypt(f.backup.export(password), password)
        assertEquals(2, f.backup.preview(entries).routes)
        routes.save(emptyList())
        f.backup.restore(entries)
        assertEquals(original, routes.load())

        val encoded = JSONArray(entries.getValue("routes.json"))
        encoded.put(encoded.getJSONObject(0))
        val duplicate = entries + ("routes.json" to encoded.toString())
        assertTrue(runCatching { f.backup.preview(duplicate) }.isFailure)
    }

    @Test fun unsupportedVersionDoesNotChangeExistingData() = isolated { f -> runBlocking {
        val before = f.fingerprint()
        val entries = f.entries().apply { put("manifest.json", """{"format":"weave-backup","version":99,"createdAt":1}""") }
        assertTrue(runCatching { f.backup.restore(entries) }.isFailure)
        assertEquals(before, f.fingerprint())
    } }

    @Test fun invalidSettingsDoNotSilentlyBecomeDefaults() = isolated { f -> runBlocking {
        val before = f.fingerprint()
        val entries = f.entries().apply { put("settings.json", """{"routingMode":"UNKNOWN","autoUpdateHours":7}""") }
        assertTrue(runCatching { f.backup.restore(entries) }.isFailure)
        assertEquals(before, f.fingerprint())
    } }

    @Test fun missingCategoryDoesNotCreateAnApparentlyCompleteRestore() = isolated { f -> runBlocking {
        val before = f.fingerprint()
        val entries = f.entries().apply { remove("custom-groups.json") }
        assertTrue(runCatching { f.backup.restore(entries) }.isFailure)
        assertEquals(before, f.fingerprint())
    } }

    @Test fun absentReferencedNodeRollsBackAllData() = isolated { f -> runBlocking {
        val before = f.fingerprint()
        val entries = f.entries().apply { put("routes.json", JSONArray().put(JSONObject().put("package", "example.app").put("name", "Example")
            .put("target", JSONObject().put("kind", "FIXED").put("subscription", f.old.id).put("node", "missing-node"))).toString()) }
        assertTrue(runCatching { f.backup.restore(entries) }.isFailure)
        assertEquals(before, f.fingerprint())
    } }

    @Test fun successfulRestorePublishesAllCategoriesAndClearsExplicitEmptySettings() = isolated { f -> runBlocking {
        val settings = RuntimeSettingsStore(f.context)
        settings.setCustomDnsEndpoint("https://resolver.invalid/private-token")
        settings.setDefaultRouteTarget(RouteTarget(RouteKind.FIXED, "Original", f.old.id, f.old.nodes.single().id))
        settings.setSystemHttpProxy(true)
        settings.setLanSharing(true)
        f.backup.restore(f.entries())
        assertEquals("Updated", f.store.get(f.old.id)!!.name)
        assertEquals(SubscriptionPayloadParser().parse(payload(1081)), SubscriptionPayloadParser().parse(f.store.readPayload(f.old.id)))
        assertTrue(f.store.readPayload(f.old.id).contains("port: 1081"))
        assertTrue(CustomProxyGroupStore(f.context).list().isEmpty())
        assertTrue(LocalRouteRuleStore(f.context).list().isEmpty())
        assertEquals(RoutingMode.DIRECT, settings.routingMode())
        assertNull(settings.defaultRouteTarget())
        assertEquals("", settings.networkPreferences().customDnsEndpoint)
        assertFalse(settings.networkPreferences().systemHttpProxy)
        assertFalse(settings.networkPreferences().lanSharing)
        assertFalse(File(f.context.noBackupFilesDir, "profile-restore.active").exists())
    } }

    @Test fun customServicesAndScopedHostsTravelWithoutWideningOldRules() = isolated { f -> runBlocking {
        val services = ServiceExitStore(f.context)
        val book = ServiceBook(mapOf(ServiceCategory.AI to RouteTarget(RouteKind.BLOCK, "")), listOf(
            CustomService(UUID.randomUUID().toString(), "Example", ServiceCategory.GAMES,
                listOf("example.org", "192.0.2.0/24"), RouteTarget(RouteKind.DIRECT, ""))))
        services.save(book)
        val store = io.weave.client.data.NetworkProfileStore(f.context)
        val host = AppDomainRule("org.example.app", "example.org", DestinationAction.DIRECT, type = LocalRuleType.DOMAIN)
        val clock = RuleClock.now(f.context)
        val timer = host.copy(app = "", until = clock.deadline(15), created = clock)
        store.save(store.read(), NetworkProfiles(appRules = listOf(host, timer)))
        assertEquals(listOf(host, timer), store.read().profiles.appRules)
        val saved = f.backup.exportEntries()
        val settings = JSONObject(saved.getValue("settings.json"))
        assertEquals(book.exits, ServiceExitCodec.decode(settings.getJSONObject("serviceExits")))
        assertEquals(0, settings.getJSONObject("networkProfiles").getJSONArray("rules").length())
        f.backup.restore(f.entries())
        assertEquals(ServiceBook(), services.book())
        f.backup.restore(saved)
        assertEquals(book, services.book())
        assertEquals(listOf(host), store.read().profiles.appRules)
    } }

    @Test fun serviceExitsAndOverrideTravelWithABackupAndAreReplacedByIt() = isolated { f -> runBlocking {
        val exits = mapOf(ServiceCategory.AI to RouteTarget(RouteKind.FIXED, "Original", f.old.id, f.old.nodes.single().id),
            ServiceCategory.GAMES to RouteTarget(RouteKind.DIRECT, ""))
        val own = ConfigOverrideStore.Saved("# mine\ntcp-concurrent: true\n", false)
        ServiceExitStore(f.context).save(exits)
        ConfigOverrideStore(f.context).save(own)
        RuntimeSettingsStore(f.context).setMergeDuplicates(true)
        val passphrase = "fixture backup password".toCharArray()
        val entries = BackupCodec.decrypt(f.backup.export(passphrase), passphrase)
        ServiceExitStore(f.context).save(emptyMap())
        ConfigOverrideStore(f.context).save(null)
        RuntimeSettingsStore(f.context).setMergeDuplicates(false)
        f.backup.restore(entries)
        assertEquals(exits, ServiceExitStore(f.context).read())
        assertEquals(own, ConfigOverrideStore(f.context).read())
        assertTrue(RuntimeSettingsStore(f.context).networkPreferences().mergeDuplicates)
        // A complete backup without them describes a profile that has none.
        f.backup.restore(f.entries())
        assertTrue(ServiceExitStore(f.context).read().isEmpty())
        assertNull(ConfigOverrideStore(f.context).read())
    } }

    @Test fun matchingNameAndSourceCannotRemapBackupSubscriptionIdentity() = isolated { f -> runBlocking {
        val id = UUID.randomUUID().toString()
        val entries = f.entries(id)
        val subs = JSONArray(entries.getValue("subscriptions.json"))
        subs.getJSONObject(0).put("name", f.old.name)
        entries["subscriptions.json"] = subs.toString()
        entries["routes.json"] = JSONArray().put(JSONObject().put("package", "example.app").put("name", "Example")
            .put("target", JSONObject().put("kind", "FIXED").put("subscription", id).put("node", f.old.nodes.single().id))).toString()
        f.backup.restore(entries)
        assertEquals(2, f.store.list().size)
        assertNotNull(f.store.get(id))
        assertEquals(f.old, f.store.get(f.old.id))
        assertEquals(id, io.weave.client.data.AppRouteStore(f.context).load().single().target.subscriptionId)
    } }

    @Test fun changesAfterPreviewInvalidateEntireRestore() = isolated { f -> runBlocking {
        val plan = f.backup.prepareRestore(f.entries())
        RuntimeSettingsStore(f.context).setBlockUdpStun(true)
        val before = f.fingerprint()
        assertTrue(runCatching { f.backup.restore(plan) }.isFailure)
        assertEquals(before, f.fingerprint())
    } }

    @Test fun versionTwoEncryptedRoundTripIncludesOfflinePolicyPacks() = isolated { f -> runBlocking {
        val policies = PolicyPackStore(f.context)
        val pack = PolicyPack("fixture-policy", "Offline", 1, "", "local://file",
            listOf(PolicyRule(PolicyRuleType.DOMAIN, "offline.example", PolicyRuleAction.REJECT)), "",
            PolicyPackIntegrity.UNSIGNED_REVIEW, active = true)
        policies.restore(pack)
        val passphrase = "fixture backup password".toCharArray()
        val output = java.io.ByteArrayOutputStream()
        f.backup.exportTo(output, passphrase)
        val bytes = output.toByteArray()
        assertEquals(2, bytes[4].toInt())
        val entries = BackupCodec.decrypt(bytes, passphrase)
        assertEquals(2, JSONObject(entries.getValue("manifest.json")).getInt("version"))
        assertEquals(1, f.backup.preview(entries).policyPacks)
        policies.setActive(pack.id, false)
        f.backup.restore(entries)
        assertTrue(policies.read(pack.id).active)
        assertEquals(pack.rules, policies.read(pack.id).rules)
    } }

    @Test fun corruptGroupCannotBeExportedAsAnEmptySuccessfulBackup() = isolated { f -> runBlocking {
        File(f.context.noBackupFilesDir, "custom-proxy-groups.enc").writeText("damaged ciphertext")
        assertTrue(runCatching { f.backup.export("fixture backup password".toCharArray()) }.isFailure)
    } }

    @Test fun malformedJsonErrorDoesNotExposePrivateSubscriptionText() = isolated { f ->
        val entries = f.entries().apply { put("subscriptions.json", "[{secret:https://private.invalid/token/PRIVATE_TOKEN") }
        val error = runCatching { f.backup.preview(entries) }.exceptionOrNull()
        assertTrue(error is BackupException)
        assertFalse(error!!.message.orEmpty().contains("PRIVATE_TOKEN"))
    }

    @Test fun rulesOnlyProfileCanBeBackedUpWithoutSelectingASubscription() = isolated { f -> runBlocking {
        f.store.delete(f.old.id)
        CustomProxyGroupStore(f.context).save(emptyList())
        val passphrase = "fixture backup password".toCharArray()
        val entries = BackupCodec.decrypt(f.backup.export(passphrase), passphrase)
        assertEquals(0, f.backup.preview(entries).subscriptions)
        assertEquals(1, f.backup.preview(entries).localRules)
        f.backup.restore(entries)
    } }

    @Test fun incompleteSubscriptionIndexCannotBeExportedAsACompleteBackup() = isolated { f -> runBlocking {
        f.context.crossProcessPreferences("encrypted_subscriptions_v1").edit().remove("subscription.${f.old.id}.name").commit()
        assertTrue(runCatching { f.backup.export("fixture backup password".toCharArray()) }.isFailure)
    } }

    @Test fun damagedPrivateDnsSettingCannotBecomeAnEmptySuccessfulExport() = isolated { f -> runBlocking {
        f.context.crossProcessPreferences("runtime_settings_v1").edit().putString("custom_dns_endpoint_encrypted", "damaged").commit()
        assertTrue(runCatching { f.backup.export("fixture backup password".toCharArray()) }.isFailure)
    } }

    @Test fun malformedSavedRouteCannotDisappearFromSuccessfulExport() = isolated { f -> runBlocking {
        f.context.crossProcessPreferences("app_routes_v1").edit().putStringSet("route.packages", setOf("example.app"))
            .putString("route.example.app.kind", "UNKNOWN").commit()
        assertTrue(runCatching { f.backup.export("fixture backup password".toCharArray()) }.isFailure)
    } }

    /** Uses the same stored inputs and lock as the VPN process. Does not start a tunnel. */
    private fun runtimeYaml(context: Context) = ProfileStorage.access(context) {
        val settings = RuntimeSettingsStore(context)
        MihomoConfigAssembler(context).assemble(
            AppRouteStore(context).load(), settings.routingMode(), settings.defaultRouteTarget(),
        ).yaml
    }

    private fun Fixture.groupsAndRoutes(group: CustomProxyGroup) = entries().apply {
        val membership = JSONArray().put(JSONObject().put("s", old.id).put("n", old.nodes.single().id))
        put("custom-groups.json", JSONArray().put(JSONObject().put("id", group.id)
            .put("name", group.name).put("strategy", group.strategy.name).put("members", membership)).toString())
        val target = JSONObject().put("kind", "GROUP").put("label", group.name).put("group", group.id)
        put("routes.json", JSONArray().put(JSONObject().put("package", "example.app").put("name", "Example")
            .put("target", target)).toString())
        put("settings.json", JSONObject().put("routingMode", "RULE").put("defaultTarget", target).toString())
    }

    @Test fun deferredEditCannotOverwriteRestoreAndNextEditReachesRuntime() = isolated { f -> runBlocking {
        withTimeout(30_000) {
            val editor = GroupProfileStore(f.context, f.repository)
            val original = editor.read()
            val restored = f.group.copy(name = "Restored group", strategy = CustomGroupStrategy.FAILOVER)
            val plan = f.backup.prepareRestore(f.groupsAndRoutes(restored))
            val enqueued = CompletableDeferred<Unit>()
            val releaseEdit = CompletableDeferred<Unit>()
            val queued = async(Dispatchers.IO) {
                enqueued.complete(Unit)
                releaseEdit.await()
                runCatching {
                    editor.change(original.epoch, f.group.id, f.group, f.group.copy(name = "Stale draft",
                        strategy = CustomGroupStrategy.LOAD_BALANCE))
                }
            }
            enqueued.await()
            try {
                f.backup.restore(plan)
                val beforeStale = f.fingerprint()
                val afterRestore = editor.read()
                assertNotEquals(original.epoch, afterRestore.epoch)
                assertEquals(restored, afterRestore.groups.single())
                assertEquals("Restored group", afterRestore.routes.single().target.label)
                assertEquals(restored.id, afterRestore.defaultTarget?.groupId)
                val groupPrefix = "  - name: \"group.${restored.id}\""
                assertTrue(runtimeYaml(f.context).contains("$groupPrefix\n    type: fallback"))
                releaseEdit.complete(Unit)
                assertTrue(queued.await().isFailure)
                assertEquals(beforeStale, f.fingerprint())
                assertTrue(runtimeYaml(f.context).contains("$groupPrefix\n    type: fallback"))

                val newEdit = restored.copy(name = "New edit", strategy = CustomGroupStrategy.LOAD_BALANCE)
                editor.change(afterRestore.epoch, restored.id, restored, newEdit)
                assertEquals(newEdit, editor.read().groups.single())
                assertEquals("New edit", AppRouteStore(f.context).load().single().target.label)
                assertEquals("New edit", editor.read().defaultTarget?.label)
                assertTrue(runtimeYaml(f.context).contains("$groupPrefix\n    type: load-balance"))
            } finally { releaseEdit.complete(Unit) }
        }
    } }

    @Test fun committedGroupEditInvalidatesOlderRestorePreviewAndAnotherDraftOfSameGroup() = isolated { f -> runBlocking {
        val editor = GroupProfileStore(f.context, f.repository)
        val epoch = editor.read().epoch
        val plan = f.backup.prepareRestore(f.entries())
        val edited = f.group.copy(name = "Committed")
        val submitted = edited.copy(name = "  Committed  ", members = edited.members + edited.members)
        val committed = editor.change(epoch, f.group.id, f.group, submitted)
        assertEquals(edited, committed.groups.single())
        assertEquals(committed, editor.read())
        val after = f.fingerprint()
        assertTrue(runCatching { f.backup.restore(plan) }.isFailure)
        assertTrue(runCatching { editor.change(epoch, f.group.id, f.group, f.group.copy(name = "Other draft")) }.isFailure)
        assertEquals(after, f.fingerprint())
        assertEquals(edited, editor.read().groups.single())
        assertEquals(epoch, editor.read().epoch)
    } }

    @Test fun preRestoreSubscriptionPruneCannotDeleteRestoredDataButNewPruneCan() = isolated { f -> runBlocking {
        val editor = GroupProfileStore(f.context, f.repository)
        val original = editor.read()
        val settings = RuntimeSettingsStore(f.context)
        val survivor = f.store.save("Survivor", "local://file", payload(1082), SubscriptionPayloadParser().parse(payload(1082)))
        val sharedNodeId = f.old.nodes.single().id
        assertEquals(sharedNodeId, survivor.nodes.single().id) // IDs are only unique within a subscription.
        val stale = (1..510).mapTo(linkedSetOf()) { "${f.old.id}/obsolete-$it" }
        val removedKey = "${f.old.id}/$sharedNodeId"
        val retainedKey = "${survivor.id}/$sharedNodeId"
        settings.setFavoriteNodeIds(stale + removedKey + retainedKey)
        f.backup.restore(f.groupsAndRoutes(f.group))
        val restored = editor.read()
        val before = f.fingerprint()
        assertTrue(runCatching { editor.deleteSubscription(original.epoch, f.old.id) }.isFailure)
        assertEquals(before, f.fingerprint())
        assertNotNull(f.store.get(f.old.id))
        assertEquals(512, settings.favoriteNodeIds().size)
        val (_, committed) = editor.deleteSubscription(restored.epoch, f.old.id)
        assertEquals(setOf(retainedKey), RuntimeSettingsStore(f.context).favoriteNodeIds())
        assertTrue(committed.groups.isEmpty())
        assertNull(f.store.get(f.old.id))
        assertEquals(RouteKind.BLOCK, AppRouteStore(f.context).load().single().target.kind)
        assertEquals(f.group.id, committed.defaultTarget?.groupId) // invalid default stays fail-closed
    } }

    @Test fun anUnchangedGroupAndMissingNewIdDoNotReauthorizeAnOldDraftOrRouteWrite() = isolated { f -> runBlocking {
        val editor = GroupProfileStore(f.context, f.repository)
        val beforeRestore = editor.read()
        f.backup.restore(f.groupsAndRoutes(f.group))
        val afterRestore = editor.read()
        assertEquals(beforeRestore.groups, afterRestore.groups)
        assertNotEquals(beforeRestore.epoch, afterRestore.epoch)
        val previouslyUnsaved = f.group.copy(id = UUID.randomUUID().toString(), name = "Unsaved")
        val beforeOldWrites = f.fingerprint()
        assertTrue(runCatching { editor.change(beforeRestore.epoch, f.group.id, f.group, f.group.copy(name = "Stale")) }
            .exceptionOrNull() is io.weave.client.data.StaleProfileEditor)
        assertTrue(runCatching { editor.change(beforeRestore.epoch, previouslyUnsaved.id, null, previouslyUnsaved) }
            .exceptionOrNull() is io.weave.client.data.StaleProfileEditor)
        var staleRouteTransformRan = false
        assertTrue(runCatching { editor.changeRoutes(beforeRestore.epoch) { staleRouteTransformRan = true; emptyList() } }
            .exceptionOrNull() is io.weave.client.data.StaleProfileEditor)
        assertFalse(staleRouteTransformRan)
        assertTrue(runCatching { editor.changeDefault(beforeRestore.epoch, RouteTarget(RouteKind.DIRECT, "Direct")) }
            .exceptionOrNull() is io.weave.client.data.StaleProfileEditor)
        assertEquals(beforeOldWrites, f.fingerprint())

        editor.change(afterRestore.epoch, previouslyUnsaved.id, null, previouslyUnsaved)
        val fresh = editor.changeRoutes(afterRestore.epoch) { current ->
            current.routes.map { it.copy(target = RouteTarget(RouteKind.GROUP, "Unsaved", groupId = previouslyUnsaved.id)) }
        }
        assertEquals(previouslyUnsaved.id, fresh?.routes?.single()?.target?.groupId)
        assertEquals(f.group.id, fresh?.defaultTarget?.groupId)
        assertEquals(setOf(f.group.id, previouslyUnsaved.id), editor.read().groups.map { it.id }.toSet())
    } }

    @Test fun confirmedDefaultChoiceReturnsTheStoredTargetWithItsCurrentGroupLabel() = isolated { f -> runBlocking {
        f.backup.restore(f.groupsAndRoutes(f.group))
        val editor = GroupProfileStore(f.context, f.repository)
        val before = editor.read()
        val written = editor.changeDefault(before.epoch, RouteTarget(RouteKind.GROUP, "Old label", groupId = f.group.id))
        assertEquals(before.routes, written.routes)
        assertEquals(before.groups, written.groups)
        assertEquals(f.group.name, written.defaultTarget?.label)
        assertEquals(f.group.id, RuntimeSettingsStore(f.context).defaultRouteTarget()?.groupId)
        assertEquals(written, editor.read())

        // A transient filesystem read failure is not evidence that a saved group was deleted.
        val groups = File(f.context.noBackupFilesDir, "custom-proxy-groups.enc")
        val saved = File(f.context.noBackupFilesDir, "temporarily-moved-groups")
        val routes = AppRouteStore(f.context)
        val savedRoutes = routes.snapshot()
        Files.move(groups.toPath(), saved.toPath())
        try {
            assertTrue(groups.mkdir())
            assertTrue(runCatching { editor.read() }.isFailure)
            assertEquals(savedRoutes, routes.snapshot())
            assertTrue(groups.delete())
            // A genuinely absent group is shown as unavailable, without erasing its stored identity.
            assertEquals(RouteKind.BLOCK, editor.read().routes.single().target.kind)
            assertEquals(savedRoutes, routes.snapshot())
        } finally {
            if (groups.isDirectory) groups.delete()
            Files.move(saved.toPath(), groups.toPath())
        }
        assertEquals(RouteKind.GROUP, editor.read().routes.single().target.kind)
    } }

    companion object {
        private fun payload(port: Int = 1080) = """proxies:
  - {name: node, type: socks5, server: fixture.invalid, port: $port}
"""
    }
}
