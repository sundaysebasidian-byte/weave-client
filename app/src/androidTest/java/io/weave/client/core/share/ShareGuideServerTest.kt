package io.weave.client.core.share

import android.content.Context
import android.content.ContextWrapper
import android.content.pm.ApplicationInfo
import android.os.SystemClock
import androidx.test.platform.app.InstrumentationRegistry
import io.weave.client.core.vpn.LanProxyAddresses
import io.weave.client.data.LanShareGrantStore
import io.weave.client.data.RuntimeSettingsStore
import java.net.ConnectException
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.file.Files
import org.junit.Assert.*
import org.junit.Test

/** Disposable local settings; the page is read over the emulator's own network address. */
class ShareGuideServerTest {
    private fun withServer(run: (Context, ShareGuideServer, String) -> Unit) {
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        val root = Files.createTempDirectory(app.cacheDir.toPath(), "share-guide").toFile()
        val context = object : ContextWrapper(app) {
            override fun getApplicationContext(): Context = this
            override fun getNoBackupFilesDir() = root
            override fun getApplicationInfo() = ApplicationInfo(app.applicationInfo).apply { dataDir = root.absolutePath }
        }
        val server = ShareGuideServer(context)
        try {
            run(context, server, LanProxyAddresses.current(app).first { ':' !in it })
        } finally {
            server.close()
            root.deleteRecursively()
        }
    }

    private fun get(
        address: String, path: String, method: String = "GET", host: String = "$address:${ShareGuide.PORT}", language: String = "en",
    ): String = Socket().use {
        it.soTimeout = 5_000
        it.connect(InetSocketAddress(address, ShareGuide.PORT), 3_000)
        it.getOutputStream().write("$method $path HTTP/1.1\r\nHost: $host\r\nAccept-Language: $language\r\n\r\n".toByteArray())
        it.getInputStream().readBytes().decodeToString()
    }

    private fun path(user: String, password: String) = "/${ShareGuide.key(user, password)}/"

    @Test fun thePageFollowsItsAccountAndTheReceiversLanguage() = withServer { context, server, address ->
        val (user, password) = RuntimeSettingsStore(context).lanProxyCredentials()
        val grants = LanShareGrantStore(context)
        val grant = grants.create(null, 60_000, 1_024)
        server.update(GuideScope(addresses = null, hotspotOnly = false, wifi = "Fixture"))

        val mine = get(address, path(user, password))
        assertTrue(mine, mine.startsWith("HTTP/1.1 200 OK\r\n") && "Cache-Control: no-store" in mine)
        assertTrue(password in mine && grant.password !in mine && "7890" in mine)
        val guest = path(grant.user, grant.password)
        assertTrue("通过这台 Weave 上网" in get(address, guest, language = "zh-CN,zh;q=0.9,en;q=0.8"))
        assertTrue("Über dieses Weave verbinden" in get(address, guest, language = "de-AT"))
        assertTrue("Connect through this Weave" in get(address, guest, language = "xx"))
        assertTrue("PROXY $address:7891" in get(address, guest + "proxy.pac"))
        assertTrue("RemovalDate" in get(address, guest + "weave.mobileconfig?wifi=Fixture"))
        assertTrue(get(address, guest, method = "HEAD").endsWith("\r\n\r\n"))

        assertEquals("", get(address, guest, host = "example.com"))
        assertEquals("", get(address, guest, method = "POST"))
        grants.remove(grant.user)
        val ended = get(address, guest)
        assertTrue(ended.startsWith("HTTP/1.1 404 ") && grant.password !in ended)
    }

    @Test fun aHotspotShareServesOnlyItsOwnGrantsAndStopsWithSharing() = withServer { context, server, address ->
        val (user, password) = RuntimeSettingsStore(context).lanProxyCredentials()
        val grants = LanShareGrantStore(context)
        val network = grants.create(null, 60_000, 1_024)
        val hotspot = grants.create(null, 60_000, 1_024, hotspotAddress = address)
        val scope = GuideScope(listOf(address), hotspotOnly = true)
        server.update(scope)
        assertTrue(get(address, path(hotspot.user, hotspot.password)).startsWith("HTTP/1.1 200"))
        assertTrue(get(address, path(network.user, network.password)).startsWith("HTTP/1.1 404"))
        assertTrue(get(address, path(user, password)).startsWith("HTTP/1.1 404"))
        // Bound to that one address only.
        assertThrows(ConnectException::class.java) { get("127.0.0.1", "/") }
        val listeners = server.javaClass.getDeclaredField("sockets").apply { isAccessible = true }
        val workers = server.javaClass.getDeclaredField("workers").apply { isAccessible = true }
        val previousListeners = listeners.get(server) as List<*>
        val previousWorkers = workers.get(server)
        server.update(scope.copy(hotspotOnly = false))
        val currentListeners = listeners.get(server) as List<*>
        assertEquals(previousListeners.size, currentListeners.size)
        previousListeners.zip(currentListeners).forEach { (before, after) -> assertSame(before, after) }
        assertNotSame(previousWorkers, workers.get(server))
        assertTrue(get(address, path(user, password)).startsWith("HTTP/1.1 200"))
        // A real request can be queued in the kernel while policy changes. Acceptance and
        // ownership registration are atomic; only the current hotspot grants can answer it.
        Socket().use { queued ->
            queued.soTimeout = 5_000
            synchronized(server) {
                queued.connect(InetSocketAddress(address, ShareGuide.PORT), 3_000)
                queued.getOutputStream().write(
                    "GET ${path(user, password)} HTTP/1.1\r\nHost: $address:${ShareGuide.PORT}\r\n\r\n".toByteArray(),
                )
                queued.getOutputStream().flush()
                server.update(scope)
            }
            assertTrue(queued.getInputStream().readBytes().decodeToString().startsWith("HTTP/1.1 404"))
        }
        assertTrue(get(address, path(hotspot.user, hotspot.password)).startsWith("HTTP/1.1 200"))
        server.update(null)
        assertThrows(ConnectException::class.java) { get(address, "/") }
    }

    @Test fun acceptedPartialRequestsAreRetiredWhenSharingChangesOrStops() = withServer { _, server, address ->
        fun currentPool(): java.util.concurrent.ThreadPoolExecutor = server.javaClass.getDeclaredField("workers")
            .apply { isAccessible = true }.get(server) as java.util.concurrent.ThreadPoolExecutor
        fun partial(): Socket {
            val pool = currentPool()
            val socket = Socket()
            try {
                socket.soTimeout = 1_000
                socket.connect(InetSocketAddress(address, ShareGuide.PORT), 3_000)
                socket.getOutputStream().write("GET / HTTP/1.1\r\nHost: $address:${ShareGuide.PORT}\r\n".toByteArray())
                socket.getOutputStream().flush()
                val deadline = SystemClock.elapsedRealtime() + 2_000
                while (pool.activeCount == 0 && SystemClock.elapsedRealtime() < deadline) Thread.sleep(10)
                assertTrue("request was accepted", pool.activeCount > 0)
                return socket
            } catch (failure: Throwable) {
                socket.close()
                throw failure
            }
        }
        fun closed(socket: Socket) {
            try {
                assertEquals(-1, socket.getInputStream().read())
            } catch (_: java.net.SocketTimeoutException) {
                fail("accepted request remained connected after sharing was retired")
            } catch (_: java.net.SocketException) {
                // A reset also proves the accepted connection is closed.
            }
        }
        server.update(GuideScope(listOf(address), false))
        partial().use { old ->
            val pool = currentPool()
            server.update(GuideScope(listOf(address), true))
            assertNotSame(pool, currentPool())
            closed(old)
            partial().use { next -> server.update(null); closed(next) }
        }
    }

    @Test fun silentClientsCannotBlockThePageForLong() = withServer { context, server, address ->
        val (user, password) = RuntimeSettingsStore(context).lanProxyCredentials()
        server.update(GuideScope(null, false))
        val silent = List(12) { Socket().apply { connect(InetSocketAddress(address, ShareGuide.PORT), 3_000) } }
        try {
            val deadline = SystemClock.elapsedRealtime() + 10_000
            var page = ""
            while (!page.startsWith("HTTP/1.1 200") && SystemClock.elapsedRealtime() < deadline) {
                page = runCatching { get(address, path(user, password)) }.getOrDefault("")
                if (page.isEmpty()) Thread.sleep(200)
            }
            assertTrue(page.startsWith("HTTP/1.1 200"))
        } finally {
            silent.forEach(Socket::close)
        }
    }
}
