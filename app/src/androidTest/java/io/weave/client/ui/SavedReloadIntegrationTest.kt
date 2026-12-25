package io.weave.client.ui

import android.app.Application
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.test.platform.app.InstrumentationRegistry
import io.weave.client.core.engine.MihomoConfigAssembler
import io.weave.client.core.vpn.VpnRuntimeState
import io.weave.client.core.vpn.WeaveVpnService
import io.weave.client.data.RuntimeSettingsStore
import io.weave.client.domain.ConnectionState
import io.weave.client.domain.RouteKind
import io.weave.client.domain.RouteTarget
import io.weave.client.domain.RoutingMode
import io.weave.client.routing.LocalRouteRuleStore
import io.weave.client.routing.LocalRuleAction
import io.weave.client.routing.LocalRuleType
import io.weave.client.subscription.SafeSubscriptionFetcher
import io.weave.client.subscription.SubscriptionRepository
import io.weave.client.transfer.BackupCodec
import io.weave.client.transfer.WeaveBackup
import io.weave.client.watchdogMillis
import java.net.InetAddress
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Test

/** Real local profile writes. The application intercepts every service launch before Android. */
class SavedReloadIntegrationTest {
    private class Fixture(context: Context) : Application() {
        val root = Files.createTempDirectory(context.cacheDir.toPath(), "saved-reload-").toFile()
        val requests = mutableListOf<String?>()
        var downloads = 0
        var beforeResponse: () -> Unit = {}
        fun repository() = SubscriptionRepository(this, fetcher = SafeSubscriptionFetcher(
            resolver = { arrayOf(InetAddress.getByAddress(byteArrayOf(1, 1, 1, 1))) },
            client = OkHttpClient.Builder().addInterceptor { chain ->
                downloads++
                beforeResponse()
                Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                    .code(200).message("fixture")
                    .body("proxies: [{name: A, type: socks5, server: example.test, port: 1080}]".toResponseBody())
                    .build()
            }.build(),
        ))
        var launch: (Intent) -> ComponentName? = { it.component }

        init { attachBaseContext(context) }

        override fun getApplicationContext(): Context = this
        override fun getNoBackupFilesDir() = root
        override fun getApplicationInfo() = ApplicationInfo(baseContext.applicationInfo).apply { dataDir = root.absolutePath }
        override fun getSharedPreferences(name: String, mode: Int) =
            baseContext.getSharedPreferences(root.name + name, mode)
        override fun startService(service: Intent): ComponentName? {
            requests += service.action
            return launch(service)
        }
    }

    private fun isolated(test: suspend (Fixture, AppViewModel) -> Unit) {
        check(InstrumentationRegistry.getArguments().getString("weaveIsolatedEmulator") == "1")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val app = Fixture(context)
        val previous = VpnRuntimeState.snapshot.value
        val owner = object : ViewModelStoreOwner {
            override val viewModelStore = ViewModelStore()
        }
        try {
            val profile = StartupProfile.read(app)
            val factory = object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>): T = AppViewModel(app, profile, app::repository) as T
            }
            runBlocking {
                withContext(Dispatchers.Main) {
                    withTimeout(watchdogMillis(local = 60_000, hosted = 240_000)) {
                        VpnRuntimeState.update(ConnectionState.DISCONNECTED)
                        val model = ViewModelProvider(owner, factory)[AppViewModel::class.java]
                        model.awaitReady()
                        test(app, model)
                    }
                }
            }
        } finally {
            InstrumentationRegistry.getInstrumentation().runOnMainSync {
                owner.viewModelStore.clear()
                VpnRuntimeState.mirror(previous)
            }
            app.root.deleteRecursively()
        }
    }

    @Test fun deniedServiceKeepsSavedEditorAndShowsReconnectWarning() = isolated { app, model ->
        model.importSubscription("First", "socks5://127.0.0.1:1080#Fixture")
        val id = requireNotNull(model.importState.first { !it.running }.completedId)
        assertTrue(app.requests.isEmpty())
        assertTrue(model.openSubscriptionEditor(id))
        assertEquals("First", model.editorState.first { !it.loading }.editor?.name)
        VpnRuntimeState.update(ConnectionState.CONNECTED)
        app.launch = { throw IllegalStateException("service rejected private fixture") }
        model.renameSubscription(id, "Second")
        val edited = model.editorState.first { !it.running }
        assertEquals(listOf(WeaveVpnService.ACTION_RELOAD), app.requests)
        assertEquals("Second", edited.editor?.name)
        assertEquals("Second", SubscriptionRepository(app).loadEditor(id).name)
        assertEquals(ReloadRequestWarning, edited.error)
        assertEquals(ReloadRequestWarning, model.dashboard.value.statusMessage)
    }

    @Test fun unresolvedServiceDoesNotTurnACommittedImportIntoAnApplySuccess() = isolated { app, model ->
        VpnRuntimeState.update(ConnectionState.CONNECTED)
        app.launch = { null }
        model.importSubscription("Saved", "socks5://127.0.0.1:1080#Fixture")
        val result = model.importState.first { !it.running }
        val id = requireNotNull(result.completedId)
        assertEquals(id, model.subscriptions.value.single().id)
        assertNull(result.error)
        assertEquals(listOf(WeaveVpnService.ACTION_RELOAD), app.requests)
        assertEquals(ReloadRequestWarning, model.dashboard.value.statusMessage)
    }

    @Test fun batchKeepsCommitWithoutOfferingAnotherDownloadWhenReloadFails() = isolated { app, model ->
        model.importSubscription("Remote", "https://fixture.example.com/sub")
        val id = requireNotNull(model.importState.first { !it.running }.completedId)
        assertEquals(1, app.downloads)
        VpnRuntimeState.update(ConnectionState.CONNECTED)
        app.launch = { throw SecurityException("service unavailable") }
        model.refreshAllRemoteSubscriptions()
        val batch = model.subscriptionRefreshState.first { !it.running }
        assertEquals(2, app.downloads)
        assertEquals(listOf(WeaveVpnService.ACTION_RELOAD), app.requests)
        assertEquals(id, batch.results.single().subscriptionId)
        assertEquals(1, batch.completed)
        assertTrue(batch.failedIds.isEmpty())
        assertEquals(ReloadRequestWarning, batch.message)
        assertEquals(ReloadRequestWarning, model.dashboard.value.statusMessage)
    }

    @Test fun confirmedReviewKeepsSuccessReceiptAndDoesNotRetainAnObsoleteWarning() = isolated { app, model ->
        model.importSubscription("Remote", "https://fixture.example.com/sub")
        val id = requireNotNull(model.importState.first { !it.running }.completedId)
        model.refreshRemoteSubscription(id)
        val offered = model.subscriptionRefreshState.first { !it.running }
        assertEquals(1, offered.reviewCount)
        assertTrue(app.requests.isEmpty())

        VpnRuntimeState.update(ConnectionState.CONNECTED)
        app.launch = { null }
        model.confirmUpdatePreview(acceptCountChange = true)
        val edited = model.editorState.first { !it.running }
        val saved = model.subscriptionRefreshState.value
        assertNull(model.updatePreview.value)
        assertEquals(ReloadRequestWarning, edited.error)
        assertEquals(ReloadRequestWarning, saved.message)
        assertEquals(0, saved.reviewCount)
        assertEquals(1, saved.completed)
        assertTrue(saved.failedIds.isEmpty())
        assertEquals(2, app.downloads)
        assertEquals(listOf(WeaveVpnService.ACTION_RELOAD), app.requests)

        app.launch = { it.component }
        model.refreshAllRemoteSubscriptions()
        val next = model.subscriptionRefreshState.first { !it.running }
        assertEquals("已刷新 1 个远程订阅", next.message)
        assertEquals(next.message, model.dashboard.value.statusMessage)
        assertEquals(3, app.downloads)
        assertEquals(List(2) { WeaveVpnService.ACTION_RELOAD }, app.requests)
    }

    @Test fun routeCommitSurvivesRejectedDispatchWithoutRepeatingTheWrite() = isolated { app, model ->
        VpnRuntimeState.update(ConnectionState.CONNECTED)
        app.launch = { throw IllegalStateException("service unavailable") }
        val saved = CompletableDeferred<Result<Unit>>()
        val direct = RouteTarget(RouteKind.DIRECT, "直连")
        model.setDefaultRouteTarget(requireNotNull(model.groupProfileEpoch.value), direct) {
            check(saved.complete(it))
        }
        saved.await().getOrThrow()
        assertEquals(RouteKind.DIRECT, model.dashboard.value.defaultRouteTarget?.kind)
        assertEquals(listOf(WeaveVpnService.ACTION_RELOAD), app.requests)
        assertEquals("已保存，但未能发起 VPN 配置重载。请重新连接以应用更改。", model.dashboard.value.statusMessage)
    }

    @Test fun routeCommittedDuringStartupRequestsTheLatestConfiguration() = isolated { app, model ->
        VpnRuntimeState.update(ConnectionState.CONNECTING)
        val saved = CompletableDeferred<Result<Unit>>()
        model.setDefaultRouteTarget(requireNotNull(model.groupProfileEpoch.value), RouteTarget(RouteKind.DIRECT, "直连")) {
            check(saved.complete(it))
        }
        saved.await().getOrThrow()
        assertEquals(RouteKind.DIRECT, RuntimeSettingsStore(app).defaultRouteTarget()?.kind)
        assertEquals(listOf(WeaveVpnService.ACTION_RELOAD), app.requests)
    }

    @Test fun localRuleCommittedDuringReloadQueuesAnotherPass() = isolated { app, _ ->
        VpnRuntimeState.update(ConnectionState.CONNECTED)
        VpnRuntimeState.update(ConnectionState.CONNECTING)
        val saved = CompletableDeferred<Boolean>()
        RoutingRulesViewModel(app).addLocalRouteRule(LocalRuleType.DOMAIN, "example.test", LocalRuleAction.REJECT) {
            check(saved.complete(it))
        }
        assertTrue(saved.await())
        assertEquals("example.test", LocalRouteRuleStore(app).list().single().value)
        assertEquals(listOf(WeaveVpnService.ACTION_RELOAD), app.requests)
    }

    @Test fun rejectedReviewedImportReloadKeepsItsReceiptDuringStartup() = isolated { app, model ->
        model.previewClientImportText("Saved", "socks5://127.0.0.1:1080#Fixture")
        val preview = requireNotNull(model.clientImportState.first { !it.running }.preview)
        assertTrue(app.requests.isEmpty())
        VpnRuntimeState.update(ConnectionState.CONNECTING)
        app.launch = { null }
        model.applyClientImport(preview.token)
        val result = model.clientImportState.first { !it.running }
        assertEquals(SubscriptionRepository(app).loadMetadata().single().id, requireNotNull(result.completed).id)
        assertEquals(listOf(WeaveVpnService.ACTION_RELOAD), app.requests)
        assertEquals(ReloadRequestWarning, result.error)
    }

    @Test fun queuedImportUsesTheSessionAtCommitAndDoesNotWakeAnIdleService() = isolated { app, model ->
        suspend fun importWhileChangingState(name: String, before: ConnectionState, after: ConnectionState) {
            val entered = CompletableDeferred<Unit>()
            val release = CountDownLatch(1)
            app.beforeResponse = {
                entered.complete(Unit)
                check(release.await(10, TimeUnit.SECONDS))
            }
            VpnRuntimeState.update(before)
            model.importSubscription(name, "https://fixture.example.com/$name")
            try {
                entered.await()
                VpnRuntimeState.update(after)
            } finally {
                release.countDown()
            }
            requireNotNull(model.importState.first { !it.running }.completedId)
        }
        importWhileChangingState("Stopped", ConnectionState.CONNECTING, ConnectionState.DISCONNECTED)
        importWhileChangingState("Failed", ConnectionState.CONNECTED, ConnectionState.ERROR)
        assertTrue(app.requests.isEmpty())
        importWhileChangingState("Started", ConnectionState.DISCONNECTED, ConnectionState.CONNECTING)
        assertEquals(3, app.downloads)
        assertEquals(listOf(WeaveVpnService.ACTION_RELOAD), app.requests)
    }

    private suspend fun deleteProxy(
        model: AppViewModel,
        state: ConnectionState,
        managed: Boolean = false,
    ) {
        model.importSubscription("Removed", "socks5://127.0.0.1:1080#Fixture")
        val id = requireNotNull(model.importState.first { !it.running }.completedId)
        assertTrue(model.openSubscriptionEditor(id))
        requireNotNull(model.editorState.first { !it.loading }.editor)
        VpnRuntimeState.update(state)
        if (managed) VpnRuntimeState.mirror(VpnRuntimeState.snapshot.value.copy(systemManagedSession = true))
        val removed = CompletableDeferred<Boolean>()
        model.deleteSubscription(id) { check(removed.complete(it)) }
        assertTrue(removed.await())
        assertFalse(model.subscriptions.value.any { it.id == id })
        assertEquals(state, model.dashboard.value.connectionState)
    }

    @Test fun deletingLastProxyWaitsForTheRuntimeBeforeAnnouncingDisconnect() = isolated { app, model ->
        deleteProxy(model, ConnectionState.CONNECTED)
        assertEquals(listOf(WeaveVpnService.ACTION_STOP), app.requests)
        assertEquals("已删除订阅「Removed」", model.dashboard.value.statusMessage)
        VpnRuntimeState.update(ConnectionState.DISCONNECTED, "已断开")
        assertEquals("已断开", model.dashboard.first { it.connectionState == ConnectionState.DISCONNECTED }.statusMessage)
    }

    @Test fun managedDeletionRevalidatesTheRuntimeWithoutAskingAndroidToDisconnect() = isolated { app, model ->
        deleteProxy(model, ConnectionState.CONNECTED, managed = true)
        assertEquals(listOf(WeaveVpnService.ACTION_RELOAD), app.requests)
        assertEquals("订阅已删除，正在安全更新运行配置", model.dashboard.value.statusMessage)
    }

    @Test fun deletingDuringStartupRetiresThePendingProxy() = isolated { app, model ->
        deleteProxy(model, ConnectionState.CONNECTING)
        assertEquals(listOf(WeaveVpnService.ACTION_STOP), app.requests)
        assertEquals("已删除订阅「Removed」", model.dashboard.value.statusMessage)
    }

    @Test fun unresolvedStopLeavesTheCommittedDeletionAndReportsUnknownVpnState() = isolated { app, model ->
        app.launch = { null }
        deleteProxy(model, ConnectionState.CONNECTED)
        assertEquals(listOf(WeaveVpnService.ACTION_STOP), app.requests)
        assertEquals("无法确认现有 VPN 状态；可在系统设置中查看或断开。", model.dashboard.value.statusMessage)
    }

    @Test fun rejectedStopDoesNotReportAReloadFailure() = isolated { app, model ->
        val settings = RuntimeSettingsStore(app)
        settings.setReconnectAfterBoot(true)
        settings.setResumableConnection(true)
        assertTrue(settings.canResumeAfterBoot())
        app.launch = { throw SecurityException("private fixture") }
        deleteProxy(model, ConnectionState.CONNECTED)
        assertFalse(settings.hasResumableConnection())
        settings.setResumableConnection(true)
        assertTrue(settings.canResumeAfterBoot())
        assertEquals(listOf(WeaveVpnService.ACTION_STOP), app.requests)
        assertEquals("无法确认现有 VPN 状态；可在系统设置中查看或断开。", model.dashboard.value.statusMessage)
    }

    @Test fun offlineUndoIsSingleUseAndNeverStartsTheVpn() = isolated { app, model ->
        model.importSubscription("Removed", "socks5://192.0.2.10:1080#Fixture")
        val id = requireNotNull(model.importState.first { !it.running }.completedId)
        assertTrue(model.openSubscriptionEditor(id))
        requireNotNull(model.editorState.first { !it.loading }.editor)
        val deleted = CompletableDeferred<Boolean>()
        model.deleteSubscription(id) { deleted.complete(it) }
        assertTrue(deleted.await())
        val offer = requireNotNull(model.undoOffer.value)
        model.undoSubscriptionDeletion(offer)
        model.undoSubscriptionDeletion(offer)
        assertNull(model.undoOffer.value)
        val restored = model.subscriptions.first { list -> list.any { it.id == id } }
        assertEquals("Removed", restored.single().name)
        assertTrue(app.requests.isEmpty())
    }

    @Test fun offlineDeletionDoesNotStartTheService() = isolated { app, model ->
        deleteProxy(model, ConnectionState.DISCONNECTED)
        assertTrue(app.requests.isEmpty())
        assertEquals("已删除订阅「Removed」", model.dashboard.value.statusMessage)
    }

    @Test fun aNewSystemOwnerRevalidatesDeletionButIgnoresManualStop() = isolated { app, model ->
        val sent = mutableListOf<Intent>()
        app.launch = { intent -> sent += intent; intent.component }
        deleteProxy(model, ConnectionState.CONNECTED)
        val deletion = sent.single()
        assertEquals(WeaveVpnService.ACTION_STOP, WeaveVpnService.commandForSession(deletion, false))
        assertEquals(WeaveVpnService.ACTION_RELOAD_IF_RUNNING, WeaveVpnService.commandForSession(deletion, true))
        WeaveVpnService.stop(app)
        assertEquals(2, sent.size)
        assertNull(WeaveVpnService.commandForSession(sent.last(), true))
        assertEquals(WeaveVpnService.ACTION_STOP, WeaveVpnService.commandForSession(sent.last(), false))
    }

    @Test fun removingAnActiveSourceInvalidatesCachedRuntimeButRemovingAnUnusedOneDoesNot() = isolated { app, _ ->
        withContext(Dispatchers.IO) {
            val repo = SubscriptionRepository(app)
            val first = repo.importText("First", "socks5://127.0.0.1:1080#Fixture")
            val second = repo.importText("Other", "socks5://127.0.0.1:1081#Other")
            val assembler = MihomoConfigAssembler(app)
            val target = RouteTarget(RouteKind.AUTO, "First", subscriptionId = first.id)
            val cached = assembler.assemble(emptyList(), RoutingMode.GLOBAL, target)
            assertEquals(setOf(first.id), cached.subscriptionIds)
            assertTrue(assembler.sourcesStillPresent(cached))
            repo.deleteLocal(second.id)
            assertTrue(assembler.sourcesStillPresent(cached))
            repo.deleteLocal(first.id)
            assertFalse(assembler.sourcesStillPresent(cached))
            val direct = assembler.assemble(emptyList(), RoutingMode.DIRECT)
            assertTrue(assembler.sourcesStillPresent(direct))
            val replacement = repo.importText("First", "socks5://127.0.0.1:1080#Fixture")
            assertNotEquals(first.id, replacement.id)
            assertFalse(assembler.sourcesStillPresent(cached))
        }
    }

    @Test fun removingAProxyPreservesAnExplicitDirectRoute() = isolated { app, model ->
        val saved = CompletableDeferred<Result<Unit>>()
        model.setDefaultRouteTarget(requireNotNull(model.groupProfileEpoch.value), RouteTarget(RouteKind.DIRECT, "直连")) {
            saved.complete(it)
        }
        saved.await().getOrThrow()
        val settings = RuntimeSettingsStore(app)
        settings.setResumableConnection(true)
        deleteProxy(model, ConnectionState.CONNECTED)
        assertTrue(settings.hasResumableConnection())
        assertEquals(listOf(WeaveVpnService.ACTION_RELOAD), app.requests)
        assertEquals(RouteKind.DIRECT, model.dashboard.value.defaultRouteTarget?.kind)
    }

    private suspend fun prepareRestore(app: Fixture, model: AppViewModel) {
        val saved = app.root.resolve("saved.backup")
        val password = "local fixture passphrase"
        // The lowest accepted work factor: key derivation is nearly all of these tests' running time.
        withContext(Dispatchers.IO) {
            saved.writeBytes(BackupCodec.encrypt(WeaveBackup(app, app.repository()).exportEntries(),
                password.toCharArray(), iterations = 100_000, formatVersion = 2))
        }
        model.readBackup(Uri.fromFile(saved), password.toCharArray())
        val opened = model.backupState.first { !it.running }
        assertNull(opened.error)
        assertNotNull(opened.preview)
    }

    private suspend fun restore(model: AppViewModel, scope: WeaveBackup.Scope) {
        val epoch = model.groupProfileEpoch.value
        model.confirmRestore(scope)
        val restored = model.backupState.first { !it.running }
        assertNull(restored.error)
        assertNotNull(restored.message)
        assertNotEquals(epoch, model.groupProfileEpoch.value)
    }

    @Test fun restoreRetiresEditorEvenWhenSubscriptionIdentitySurvives() = isolated { app, model ->
        model.importSubscription("Remote", "https://fixture.example.com/sub")
        val id = requireNotNull(model.importState.first { !it.running }.completedId)
        assertTrue(model.openSubscriptionEditor(id))
        assertNotNull(model.editorState.first { !it.loading }.editor)
        prepareRestore(app, model)
        restore(model, WeaveBackup.Scope.ALL)
        assertEquals(id, model.subscriptions.value.single().id)
        model.renameSubscription(id, "Stale")
        val state = model.editorState.first { !it.running }
        assertEquals("Remote", SubscriptionRepository(app).loadEditor(id).name)
        assertEquals(SubscriptionEditorState(), state)
        assertTrue(model.openSubscriptionEditor(id))
        assertEquals("Remote", model.editorState.first { !it.loading }.editor?.name)
    }

    @Test fun restoringOnlyRoutesRetiresAPreviewAndItsReceipt() = isolated { app, model ->
        model.importSubscription("Remote", "https://fixture.example.com/sub")
        val id = requireNotNull(model.importState.first { !it.running }.completedId)
        model.refreshRemoteSubscription(id)
        assertEquals(1, model.subscriptionRefreshState.first { !it.running }.reviewCount)
        assertNotNull(model.updatePreview.value)
        prepareRestore(app, model)
        restore(model, WeaveBackup.Scope.ROUTES)
        assertNull(model.updatePreview.value)
        assertEquals(SubscriptionRefreshState(), model.subscriptionRefreshState.value)
        model.confirmUpdatePreview(true)
        assertFalse(model.editorState.value.running)
        model.refreshRemoteSubscription(id)
        assertEquals(1, model.subscriptionRefreshState.first { !it.running }.reviewCount)
        assertEquals(3, app.downloads)
    }

    @Test fun rejectedRestoreKeepsTheExistingReviewUsable() = isolated { app, model ->
        model.importSubscription("Remote", "https://fixture.example.com/sub")
        val id = requireNotNull(model.importState.first { !it.running }.completedId)
        model.refreshRemoteSubscription(id)
        val receipt = model.subscriptionRefreshState.first { !it.running }
        val preview = requireNotNull(model.updatePreview.value)
        val epoch = model.groupProfileEpoch.value
        prepareRestore(app, model)
        // A local change to another record invalidates the backup plan only.
        model.importSubscription("Local", "socks5://127.0.0.1:1080#Local")
        requireNotNull(model.importState.first { !it.running }.completedId)
        model.confirmRestore()
        val rejected = model.backupState.first { !it.running }
        assertNotNull(rejected.error)
        assertEquals(epoch, model.groupProfileEpoch.value)
        assertSame(preview, model.updatePreview.value)
        assertSame(receipt, model.subscriptionRefreshState.value)
        model.confirmUpdatePreview(true)
        assertNull(model.editorState.first { !it.running }.error)
        assertEquals(1, model.subscriptionRefreshState.value.completed)
        assertEquals(2, app.downloads)
    }

    @Test fun restoreDoesNotWaitForPendingSubscriptionDownload() = isolated { app, model ->
        model.importSubscription("Remote", "https://fixture.example.com/sub")
        requireNotNull(model.importState.first { !it.running }.completedId)
        prepareRestore(app, model)
        val entered = CompletableDeferred<Unit>()
        val release = CountDownLatch(1)
        app.beforeResponse = {
            entered.complete(Unit)
            check(release.await(10, TimeUnit.SECONDS))
        }
        model.refreshAllRemoteSubscriptions()
        try {
            entered.await()
            restore(model, WeaveBackup.Scope.ROUTES)
            assertEquals(SubscriptionRefreshState(), model.subscriptionRefreshState.value)
        } finally {
            release.countDown()
        }
    }
}
