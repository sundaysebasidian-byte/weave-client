package io.weave.client.core.share

import android.content.Context
import android.content.res.Configuration
import android.os.SystemClock
import android.util.Log
import io.weave.client.R
import io.weave.client.core.engine.MihomoConfigAssembler
import io.weave.client.core.vpn.LanProxyAddresses
import io.weave.client.data.LanShareGrantStore
import io.weave.client.data.RuntimeSettingsStore
import java.io.IOException
import java.io.InputStream
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.time.Instant
import java.util.Locale
import java.util.concurrent.SynchronousQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/** Where the core shares the proxy right now; null [addresses] means every local network of this phone. */
internal data class GuideScope(val addresses: List<String>?, val hotspotOnly: Boolean, val wifi: String? = null)

/** Serves [ShareGuide] while sharing is on. It never forwards traffic and reads only the first request lines. */
internal class ShareGuideServer(context: Context) {
    private val app = context.applicationContext
    private var scope: GuideScope? = null
    private var sockets = emptyList<ServerSocket>()
    private var workers: ThreadPoolExecutor? = null
    private val clients = mutableSetOf<Socket>()

    @Synchronized
    fun update(next: GuideScope?) {
        if (next == scope && (next == null || sockets.isNotEmpty() && sockets.none(ServerSocket::isClosed))) return
        close()
        if (next == null || next.addresses?.isEmpty() == true) return
        scope = next
        // A crowd of slow clients must not hold more than a few threads.
        val pool = ThreadPoolExecutor(0, 4, 5, TimeUnit.SECONDS, SynchronousQueue())
        workers = pool
        sockets = (next.addresses ?: listOf(null)).mapNotNull { address ->
            val socket = ServerSocket()
            try {
                socket.reuseAddress = true
                socket.bind(if (address == null) InetSocketAddress(ShareGuide.PORT) else InetSocketAddress(address, ShareGuide.PORT), 8)
                socket
            } catch (_: IOException) {
                runCatching { socket.close() }
                Log.w(TAG, "The guide page has no port")
                null
            }
        }
        for (socket in sockets) Thread({ accept(socket, next, pool) }, "share-guide").apply { isDaemon = true }.start()
    }

    @Synchronized
    fun close() {
        sockets.forEach { runCatching { it.close() } }
        sockets = emptyList()
        // A worker blocked on a request stream does not stop on Thread.interrupt().
        // Retire accepted clients as well as listeners before publishing a new scope.
        clients.forEach { runCatching { it.close() } }
        clients.clear()
        workers?.shutdownNow()
        workers = null
        scope = null
    }

    private fun accept(server: ServerSocket, scope: GuideScope, pool: ThreadPoolExecutor) {
        while (!server.isClosed) {
            val client = try {
                server.accept()
            } catch (_: IOException) {
                return
            }
            val owned = synchronized(this) {
                // An accept returning after close must not bind itself to the next scope.
                if (workers !== pool || server.isClosed) false else clients.add(client)
            }
            if (!owned) {
                runCatching { client.close() }
                return
            }
            try {
                pool.execute {
                    try {
                        client.use { runCatching { serve(it, scope) } }
                    } finally {
                        synchronized(this) { clients.remove(client) }
                    }
                }
            } catch (_: java.util.concurrent.RejectedExecutionException) {
                runCatching { client.close() }
                synchronized(this) { clients.remove(client) }
            }
        }
    }

    private fun serve(client: Socket, scope: GuideScope) {
        val host = client.localAddress.hostAddress?.substringBefore('%') ?: return
        // An open share listens everywhere, like the proxy itself; only local networks get an answer.
        if (host !in (scope.addresses ?: LanProxyAddresses.current(app))) return
        client.soTimeout = 3_000
        val lines = readHead(client.getInputStream()) ?: return
        val request = lines.first().split(' ')
        val headers = lines.drop(1).associate { it.substringBefore(':').trim().lowercase(Locale.ROOT) to it.substringAfter(':', "").trim() }
        if (request.size != 3 || request[0] != "GET" && request[0] != "HEAD") return
        // A name that points here must not let another site read the page.
        if (headers["host"] != "${ShareGuide.literal(host)}:${ShareGuide.PORT}") return
        val words = wording(headers["accept-language"].orEmpty())
        val reply = ShareGuide.answer(request[1], host, scope.wifi, headers["user-agent"].orEmpty(), accounts(host, scope)) {
            words.getString(TEXTS.getValue(it))
        }
        val head = buildString {
            append("HTTP/1.1 ${reply.status} ${if (reply.status == 200) "OK" else "Not available"}\r\n")
            append("Content-Type: ${reply.type}\r\nContent-Length: ${reply.body.size}\r\nConnection: close\r\nCache-Control: no-store\r\n")
            append("X-Content-Type-Options: nosniff\r\nReferrer-Policy: no-referrer\r\n")
            append("Content-Security-Policy: default-src 'none'; style-src 'unsafe-inline'; form-action 'self'; base-uri 'none'; frame-ancestors 'none'\r\n")
            reply.attachment?.let { append("Content-Disposition: attachment; filename=\"$it\"\r\n") }
            append("\r\n")
        }
        client.getOutputStream().run {
            write(head.toByteArray())
            if (request[0] == "GET") write(reply.body)
            flush()
        }
    }

    private fun accounts(host: String, scope: GuideScope): List<GuideAccess> = buildList {
        if (!scope.hotspotOnly) runCatching { RuntimeSettingsStore(app).lanProxyCredentials() }.onSuccess { (user, password) ->
            add(GuideAccess(user, password, MihomoConfigAssembler.MIXED_PORT))
        }
        runCatching { LanShareGrantStore(app).active() }.getOrDefault(emptyList())
            .filter { it.hotspotAddress == if (scope.hotspotOnly) host else null }
            .mapTo(this) {
                GuideAccess(it.user, it.password, LanShareGrantStore.PORT,
                    Instant.now().plusMillis(it.expiresAtMs - SystemClock.elapsedRealtime()))
            }
    }

    private fun wording(accepted: String) = app.createConfigurationContext(Configuration(app.resources.configuration).apply {
        val wanted = accepted.take(200).split(',').map { it.substringBefore(';').trim() }.filter { TAG_SYNTAX.matches(it) }.take(5)
        setLocales(android.os.LocaleList.forLanguageTags((wanted + "en").joinToString(",")))
    })

    companion object {
        private const val TAG = "ShareGuide"
        private const val MAX_HEAD = 8_192
        private val TAG_SYNTAX = Regex("[A-Za-z]{2,8}(-[A-Za-z0-9]{1,8}){0,3}")
        private val TEXTS = mapOf(
            GuideText.TITLE to R.string.sg_title, GuideText.EXPIRED to R.string.sg_expired,
            GuideText.APPLE_MOBILE to R.string.sg_apple_mobile, GuideText.WIFI_NAME to R.string.sg_wifi_name,
            GuideText.DOWNLOAD to R.string.sg_download, GuideText.APPLE_MANUAL to R.string.sg_apple_manual,
            GuideText.MAC to R.string.sg_mac, GuideText.WINDOWS to R.string.sg_windows,
            GuideText.HARMONY to R.string.sg_harmony,
            GuideText.ANDROID to R.string.sg_android, GuideText.LINUX to R.string.sg_linux,
            GuideText.SETUP_ADDRESS to R.string.sg_setup_address, GuideText.SERVER to R.string.sg_server,
            GuideText.PORT to R.string.sg_port, GuideText.USER to R.string.sg_user,
            GuideText.PASSWORD to R.string.sg_password, GuideText.REMOVE to R.string.sg_remove,
        )

        /** The request line and headers, or null when they are too long, too slow or cut off. */
        internal fun readHead(input: InputStream, clock: () -> Long = System::nanoTime): List<String>? {
            val start = clock()
            val head = StringBuilder()
            while (!head.endsWith("\r\n\r\n")) {
                val byte = input.read()
                if (byte < 0 || head.length >= MAX_HEAD || clock() - start > 5_000_000_000L) return null
                head.append(byte.toChar())
            }
            return head.trimEnd().lines()
        }
    }
}
