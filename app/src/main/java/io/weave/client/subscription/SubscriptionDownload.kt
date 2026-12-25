package io.weave.client.subscription

import android.content.Context
import io.weave.client.core.diagnostics.DiagnosticNetwork
import io.weave.client.core.diagnostics.PrivateCoreConnections
import io.weave.client.core.vpn.VpnRuntimeState
import io.weave.client.core.vpn.isCurrentTun
import io.weave.client.data.RuntimeSettingsStore
import io.weave.client.domain.RouteKind
import io.weave.client.domain.RoutingMode
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import okhttp3.OkHttpClient
import okhttp3.Dispatcher
import java.io.IOException

/** Only transport failures can trigger a second attempt. Validation, TLS and audit failures stop here. */
internal class SubscriptionConnectionFailure(message: String, cause: Throwable? = null) :
    SubscriptionImportException(message, cause)

internal suspend fun <T> downloadWithRetry(
    retry: Boolean, once: Boolean, direct: suspend () -> T, proxy: suspend () -> T,
): T {
    if (once) return proxy()
    return try {
        direct()
    } catch (failure: SubscriptionConnectionFailure) {
        if (!retry) throw failure
        currentCoroutineContext().ensureActive()
        proxy()
    }
}

internal class SubscriptionDownload(private val context: Context, private val standard: SafeSubscriptionFetcher) {
    private val dispatcher = Dispatcher()
    private fun client() = OkHttpClient.Builder().dispatcher(dispatcher)
        .connectionPool(okhttp3.ConnectionPool(0, 1, java.util.concurrent.TimeUnit.SECONDS))

    // A request through a hostname-resolving HTTP/SOCKS proxy would lose the checked DNS answers.
    // Bind sockets to this TUN instead. OkHttp still connects to the validated IP and verifies the host.
    private fun tunnel(revision: Long): SafeSubscriptionFetcher {
        val network = DiagnosticNetwork.capture(context)
        val settings = RuntimeSettingsStore(context)
        if (network == null || !VpnRuntimeState.snapshot.value.isCurrentTun(revision) ||
            settings.routingMode() == RoutingMode.DIRECT ||
            settings.defaultRouteTarget()?.kind in setOf(RouteKind.DIRECT, RouteKind.BLOCK)) {
            throw SubscriptionImportException("请先连接 VPN")
        }
        val client = network.bind(client().addNetworkInterceptor { chain ->
            val socket = chain.connection()?.socket() ?: throw IOException()
            val confirmed = try {
                PrivateCoreConnections.usesProxy(context, socket)
            } catch (error: Exception) {
                throw IOException("Proxy route unavailable", error)
            }
            if (!confirmed || !VpnRuntimeState.snapshot.value.isCurrentTun(revision)) throw IOException()
            chain.proceed(chain.request())
        })
        return SafeSubscriptionFetcher(client = client, resolver = { host ->
            PrivateCoreConnections.resolve(context, host).also { addresses ->
                check(addresses.isNotEmpty() && addresses.all(PublicSubscriptionAddress::isPublic))
            }
        })
    }

    suspend fun <T> run(options: SubscriptionOptions, once: Boolean, stillCurrent: () -> Boolean,
        block: suspend (SafeSubscriptionFetcher) -> T): T {
        val runtime = VpnRuntimeState.snapshot.value
        val retry = options.retryViaProxy && runtime.isCurrentTun(runtime.revision)
        return downloadWithRetry(retry, once, direct = {
            // Never bypass another VPN. Only an explicitly opted-in source tries a physical
            // connection first while Weave owns the live tunnel.
            if (!retry) return@downloadWithRetry block(standard)
            val physical = DiagnosticNetwork.capture(context)?.let { DiagnosticNetwork.capturePhysical(context) }
                ?: throw SubscriptionConnectionFailure("无法连接订阅服务器，请检查当前网络或暂时关闭其他 VPN 后重试")
            if (!VpnRuntimeState.snapshot.value.isCurrentTun(runtime.revision)) {
                throw SubscriptionImportException("请先连接 VPN")
            }
            block(SafeSubscriptionFetcher(client = physical.bind(client()), resolver = physical::resolve))
        }, proxy = {
            check(stillCurrent()) { "订阅已变化，请重新预览" }
            block(tunnel(runtime.revision))
        })
    }
}
