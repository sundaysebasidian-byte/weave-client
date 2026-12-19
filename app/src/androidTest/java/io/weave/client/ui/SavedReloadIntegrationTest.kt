package io.weave.client.ui

import android.app.Application
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.test.platform.app.InstrumentationRegistry
import io.weave.client.core.vpn.VpnRuntimeState
import io.weave.client.core.vpn.WeaveVpnService
import io.weave.client.domain.ConnectionState
import io.weave.client.domain.RouteKind
import io.weave.client.domain.RouteTarget
import io.weave.client.subscription.SafeSubscriptionFetcher
import io.weave.client.subscription.SubscriptionRepository
import java.net.InetAddress
import java.nio.file.Files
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
        fun repository() = SubscriptionRepository(this, fetcher = SafeSubscriptionFetcher(
            resolver = { arrayOf(InetAddress.getByAddress(byteArrayOf(1, 1, 1, 1))) },
            client = OkHttpClient.Builder().addInterceptor { chain ->
                downloads++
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
                    withTimeout(20_000) {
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
}
