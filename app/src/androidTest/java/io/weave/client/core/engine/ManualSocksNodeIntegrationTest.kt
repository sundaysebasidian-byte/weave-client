package io.weave.client.core.engine

import android.content.Context
import android.content.ContextWrapper
import android.content.pm.ApplicationInfo
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.weave.client.core.bridge.NativeBridge
import io.weave.client.domain.RouteKind
import io.weave.client.domain.RouteTarget
import io.weave.client.domain.RoutingMode
import io.weave.client.subscription.ManualSocksNode
import io.weave.client.subscription.SubscriptionRepository
import io.weave.client.subscription.SubscriptionSecretStore
import java.io.DataInputStream
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.file.Files
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ManualSocksNodeIntegrationTest {
    @Test fun encryptedCreateAndEditRouteTheSameStableNodeToTwoLocalTcpRelays(): Unit = runBlocking {
        val base = InstrumentationRegistry.getInstrumentation().targetContext
        val root = Files.createTempDirectory(base.cacheDir.toPath(), "manual-node-").toFile()
        val context = object : ContextWrapper(base) {
            override fun getApplicationContext(): Context = this
            override fun getNoBackupFilesDir(): File = root
            override fun getCacheDir(): File = File(root, "cache").apply { mkdirs() }
            override fun getApplicationInfo(): ApplicationInfo = ApplicationInfo(base.applicationInfo).apply { dataDir = root.absolutePath }
        }
        val workers = Executors.newFixedThreadPool(2)
        val loopback = InetAddress.getByAddress(byteArrayOf(127,0,0,1))
        val servers = List(2) { ServerSocket(0, 1, loopback).apply { soTimeout = 12_000 } }
        try {
            val replies = servers.mapIndexed { i, server -> workers.submit {
                server.accept().use { serve(it, authenticated = i == 1, reply = "reply-$i") }
            } }
            val store = SubscriptionSecretStore(context)
            val repo = SubscriptionRepository(context)
            val saved = repo.createManualSocks(ManualSocksNode("Manual", "127.0.0.1", servers[0].localPort.toString(), "", ""))
            assertTrue(saved.manualNode)
            val nodeId = repo.loadNodes(saved.id).single().id
            val target = RouteTarget(RouteKind.FIXED, "fixture", saved.id, nodeId)
            val engine = MihomoEngineAdapter(context)
            val assembler = MihomoConfigAssembler(context, secretStore = store)
            NativeBridge.initialize(context).getOrThrow()
            for (i in servers.indices) {
                if (i == 1) {
                    val editor = repo.loadManualSocks(saved.id)
                    val updated = repo.editManualSocks(saved.id, editor,
                        ManualSocksNode("Manual", "127.0.0.1", servers[i].localPort.toString(), "fixture-user", "fixture-secret"))
                    assertEquals(saved.id, updated.id)
                    assertEquals(nodeId, repo.loadNodes(saved.id).single().id)
                    assertFalse(File(root, "subscriptions").listFiles().orEmpty().any { it.readText().contains("fixture-secret") })
                    assertTrue(runCatching { repo.editManualSocks(saved.id, editor, editor.node) }.isFailure)
                }
                val inbound = ServerSocket(0, 1, loopback).use { it.localPort }
                val profile = assembler.assemble(emptyList(), RoutingMode.GLOBAL, target).yaml + "\nmixed-port: $inbound\n"
                engine.validate(profile).getOrThrow()
                NativeProfileFile(context.cacheDir).withProfile(profile) { NativeBridge.loadConfiguration(it).getOrThrow() }
                Socket(loopback, inbound).use { client ->
                    client.soTimeout = 5_000
                    val out = client.getOutputStream()
                    val input = client.getInputStream().bufferedReader()
                    out.write("CONNECT fixture.invalid:443 HTTP/1.1\r\nHost: fixture.invalid:443\r\n\r\n".toByteArray())
                    out.flush()
                    assertTrue(input.readLine().contains("200"))
                    while (!input.readLine().isNullOrEmpty()) { }
                    out.write("local-ping\n".toByteArray()); out.flush()
                    assertEquals("reply-$i", input.readLine())
                }
                replies[i].get(5, TimeUnit.SECONDS)
                engine.stop()
            }
        } finally {
            if (NativeBridge.isInitialized) NativeBridge.reset()
            servers.forEach(ServerSocket::close)
            workers.shutdownNow()
            root.deleteRecursively()
        }
    }

    private fun serve(socket: Socket, authenticated: Boolean, reply: String) {
        socket.soTimeout = 6_000
        val input = DataInputStream(socket.getInputStream())
        val out = socket.getOutputStream()
        fun bytes(n: Int) = ByteArray(n).also(input::readFully)
        assertEquals(5,input.readUnsignedByte())
        val method = if (authenticated) 2 else 0
        assertTrue(method.toByte() in bytes(input.readUnsignedByte()))
        out.write(byteArrayOf(5,method.toByte())); out.flush()
        if (authenticated) {
            assertEquals(1,input.readUnsignedByte())
            assertEquals("fixture-user",String(bytes(input.readUnsignedByte())))
            assertEquals("fixture-secret",String(bytes(input.readUnsignedByte())))
            out.write(byteArrayOf(1,0)); out.flush()
        }
        assertArrayEquals(byteArrayOf(5,1,0,3),bytes(4))
        assertEquals("fixture.invalid",String(bytes(input.readUnsignedByte())))
        assertEquals(443,input.readUnsignedShort())
        out.write(byteArrayOf(5,0,0,1,127,0,0,1,0,0)); out.flush()
        assertEquals("local-ping", input.bufferedReader().readLine())
        out.write((reply + "\n").toByteArray()); out.flush()
    }
}
