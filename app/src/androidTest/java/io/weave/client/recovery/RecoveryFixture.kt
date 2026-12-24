package io.weave.client.recovery

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.weave.client.data.RuntimeSettingsStore
import io.weave.client.domain.RouteKind
import io.weave.client.domain.RouteTarget
import io.weave.client.domain.RoutingMode
import io.weave.client.onEmulator
import io.weave.client.subscription.SubscriptionPayloadParser
import io.weave.client.subscription.SubscriptionSecretStore
import kotlinx.coroutines.runBlocking
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Leaves a profile behind for tools/tests/connection-recovery. Skipped in every ordinary run. */
@RunWith(AndroidJUnit4::class)
class RecoveryFixture {
    @Test fun prepare() = runBlocking {
        val arguments = InstrumentationRegistry.getArguments()
        val exit = arguments.getString("recoveryExit")
        assumeTrue(exit != null && onEmulator())
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val store = SubscriptionSecretStore(context)
        store.list().filter { it.name == NAME }.forEach { store.delete(it.id) }
        val payload = """proxies:
            |- {name: ss-a, type: ss, server: 10.0.2.2, port: 18388, cipher: aes-128-gcm, password: fixture}
            |- {name: ss-b, type: ss, server: 10.0.2.2, port: 18389, cipher: aes-128-gcm, password: fixture}
            |- {name: hy-a, type: hysteria2, server: 10.0.2.2, port: 18443, password: fixture, skip-cert-verify: true, sni: node.test}
            |- {name: hy-b, type: hysteria2, server: 10.0.2.2, port: 18444, password: fixture, skip-cert-verify: true, sni: node.test}
            |""".trimMargin()
        val saved = store.save(NAME, "inline://fixture", payload, SubscriptionPayloadParser().parse(payload))
        val settings = RuntimeSettingsStore(context)
        settings.setRoutingMode(RoutingMode.GLOBAL)
        settings.setDefaultRouteTarget(
            if (exit == "auto") RouteTarget(RouteKind.AUTO, NAME, saved.id)
            else RouteTarget(RouteKind.FIXED, exit!!, saved.id, saved.nodes.single { it.name == exit }.id),
        )
    }

    private companion object { const val NAME = "Recovery fixture" }
}
