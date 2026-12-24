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
        server.update(scope.copy(hotspotOnly = false))
        assertTrue(get(address, path(user, password)).startsWith("HTTP/1.1 200"))
        server.update(null)
        assertThrows(ConnectException::class.java) { get(address, "/") }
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
