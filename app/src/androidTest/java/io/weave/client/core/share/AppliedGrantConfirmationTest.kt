package io.weave.client.core.share

import android.os.Build
import androidx.test.platform.app.InstrumentationRegistry
import io.weave.client.BuildConfig
import io.weave.client.core.ipc.CoreClient
import io.weave.client.core.vpn.VpnRuntimeState
import io.weave.client.core.vpn.WeaveVpnService
import io.weave.client.data.LanShareGrant
import io.weave.client.data.LanShareGrantStore
import io.weave.client.data.TrustedLanStore
import io.weave.client.domain.ConnectionState
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test

/** Opt-in only: already connected, scoped test network on a disposable Android emulator.
 * Does not enable sharing or contact another device. Tests the real :vpn mirror and actual listener.
 */
class AppliedGrantConfirmationTest {
    @Test fun savedGrantIsNotAppliedUntilTheMatchingListenerAcceptsIt() = runBlocking {
        val args = InstrumentationRegistry.getArguments()
        assumeTrue(args.getString("isolatedShareConfirmation") == "true")
        check(BuildConfig.DEBUG && BuildConfig.APPLICATION_ID.endsWith(".acceptance"))
        check(Build.VERSION.SDK_INT >= 29 && (Build.FINGERPRINT.contains("generic") || Build.MODEL.contains("sdk_gphone")))
        val host = requireNotNull(args.getString("shareFixtureAddress"))
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val store = LanShareGrantStore(context)
        val policy = TrustedLanStore(context).policy()
        check(policy.restricted) { "Use an existing scoped QA network; this test never enables sharing." }
        var created: LanShareGrant? = null
        instrumentation.runOnMainSync { CoreClient.attach(context) }
        try {
            check(CoreClient.awaitConnected(5_000))
            check(VpnRuntimeState.snapshot.value.state == ConnectionState.CONNECTED)
            val grant = store.create(null, 90_000, 262144, label = "QA", hotspotAddress = host.takeIf { policy.hotspotOnly })
            created = grant
            val receipt = ConfiguredGrant.receipt(host, grant.user, grant.password)
            assertFalse(receipt in VpnRuntimeState.snapshot.value.configuredGrantReceipts)
            WeaveVpnService.reload(context)
            withTimeout(20_000) {
                VpnRuntimeState.snapshot.first { it.state == ConnectionState.CONNECTED && receipt in it.configuredGrantReceipts }
                while (!confirmLocalGrant(context, host, grant)) delay(200)
            }
        } finally {
            try {
                created?.let { grant ->
                    store.remove(grant.user)
                    try {
                        if (!io.weave.client.core.diagnostics.CoreApi(context).revokeSharedGrant(grant.user)) WeaveVpnService.stop(context)
                    } finally { WeaveVpnService.reloadIfRunning(context) }
                }
            } finally { instrumentation.runOnMainSync { CoreClient.detach() } }
        }
    }
}
