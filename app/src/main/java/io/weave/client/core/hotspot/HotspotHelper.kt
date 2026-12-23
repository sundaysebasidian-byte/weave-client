package io.weave.client.core.hotspot

import android.net.ConnectivityManager
import android.net.Network
import android.os.Binder
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import java.util.concurrent.Callable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import kotlin.system.exitProcess

/**
 * Runs with the shell's permissions, in its own process.
 *
 * Android forwards hotspot traffic past every VPN. The helper publishes two interfaces as test
 * networks and tells Android to prefer them as the hotspot's upstream; Weave's core reads both. One
 * lives as long as `:vpn`, the other as long as this process, so when either dies Android finds the
 * other instead of falling back to the physical network.
 *
 * If Android ever does choose the physical network, the hotspot is turned off at once.
 */
class HotspotHelper(private val exits: Boolean = true) : IHotspotHelper.Stub() {
    /** Shizuku creates the service through this constructor. */
    @Suppress("unused", "UNUSED_PARAMETER")
    constructor(context: android.content.Context) : this()

    private class Lane(val name: String, val held: ParcelFileDescriptor?, val keepAlive: ConnectivityManager.NetworkCallback)

    private val thread = HandlerThread("weave-hotspot").apply { start() }
    private val handler = Handler(thread.looper)
    /** Not [handler]: closing waits on that thread for the news that the hotspot is off. */
    private val executor: Executor = Executors.newSingleThreadExecutor()
    private val system by lazy(::HotspotSystem)

    init {
        handler.post(HotspotSystem::becomeShell)
        executor.execute(HotspotSystem::becomeShell)
    }

    private var owner: IBinder? = null
    private var ownerDeath: IBinder.DeathRecipient? = null
    private var events: IHotspotEvents? = null
    private val lanes = mutableListOf<Lane>()
    @Volatile private var tethered: Map<String, Int> = emptyMap()
    private var upstream: Network? = null
    private var upstreamName: String? = null
    private var devices: List<Bundle> = emptyList()
    private var problem: HotspotProblem? = null
    private var code = 0
    private var wanted = false
    private var restarting = false
    private var requesting = false
    private val escapes = ArrayDeque<Long>()

    private val tetherEvents = object : HotspotSystem.Events() {
        override fun onInterfaces(types: Map<String, Int>) {
            tethered = types
            known.countDown()
            handler.post {
                if (types.isEmpty()) devices = emptyList()
                // The upstream of the previous session may still be reported for a moment.
                else handler.postDelayed(::guard, SETTLE_MS)
                report()
            }
        }

        override fun onUpstream(network: Network?) {
            val name = network?.let { runCatching { system.connectivity.getLinkProperties(it)?.interfaceName }.getOrNull() }
            handler.post {
                upstream = network
                upstreamName = name
                guard()
                report()
            }
        }

        override fun onDevices(devices: List<Bundle>) {
            handler.post {
                this@HotspotHelper.devices = devices
                report()
            }
        }
    }
    private var observing = false
    @Volatile private var known = CountDownLatch(1)

    private fun <T> onThread(block: () -> T): T {
        if (Thread.currentThread() === thread) return block()
        val task = FutureTask(Callable(block))
        handler.post(task)
        return try {
            task.get()
        } catch (e: java.util.concurrent.ExecutionException) {
            throw e.cause ?: e
        }
    }

    override fun version(): Int = HotspotWire.VERSION

    override fun open(owner: IBinder, events: IHotspotEvents, surviving: Array<String>, ipv6: Boolean): Bundle = onThread {
        if (!close()) Bundle().apply { putString(HotspotWire.PROBLEM, HotspotProblem.STUCK.name) }
        else try {
            val death = IBinder.DeathRecipient { onThread { retire() } }
            owner.linkToDeath(death, 0)
            this.owner = owner
            ownerDeath = death
            this.events = events
            problem = null
            escapes.clear()
            val described = ArrayList<Bundle>()
            for (name in surviving) if (system.networkOf(name) != null) adopt(name)
            // The first lane belongs to `:vpn` and the second to this process.
            val tokens = (if (lanes.isEmpty()) listOf(owner) else emptyList()) + Binder()
            for (token in tokens) described += lane(token, if (token === owner) 0 else 1, ipv6)
            system.prefer(true)
            if (!observing) {
                known = CountDownLatch(1)
                system.observe(executor, tetherEvents)
                observing = true
                // A hotspot that is already on has to be restarted, so find out before anyone starts it.
                known.await(KNOWN_MS, TimeUnit.MILLISECONDS)
            }
            Bundle().apply { putParcelableArrayList(HotspotWire.LANES, described) }
        } catch (e: Exception) {
            close()
            Bundle().apply {
                putString(HotspotWire.PROBLEM, HotspotProblem.UNSUPPORTED.name)
                putString(HotspotWire.NAME, e.javaClass.simpleName)
            }
        }
    }

    private fun hold(name: String): ConnectivityManager.NetworkCallback {
        val callback = object : ConnectivityManager.NetworkCallback() {}
        system.connectivity.requestNetwork(system.requestFor(name), callback, handler)
        return callback
    }

    private fun adopt(name: String) {
        lanes += Lane(name, null, hold(name))
    }

    private fun lane(token: IBinder, index: Int, ipv6: Boolean): Bundle {
        // Documentation ranges: they never collide with a real network, and unlike a private IPv6
        // range the devices accept them as a way to the internet.
        val inet4 = "192.0.2.${index * 4 + 2}/30"
        val inet6 = if (ipv6) "2001:db8:0:$index::2/64" else null
        val dns = listOfNotNull("192.0.2.${index * 4 + 1}", inet6?.let { "2001:db8:0:$index::1" })
        val tun = system.createTun(listOfNotNull(inet4, inet6))
        try {
            system.publish(tun.name, dns, token)
            val deadline = SystemClock.elapsedRealtime() + PUBLISH_MS
            while (system.networkOf(tun.name) == null) {
                check(SystemClock.elapsedRealtime() < deadline) { "The test network did not appear" }
                Thread.sleep(50)
            }
            lanes += Lane(tun.name, tun.descriptor, hold(tun.name))
        } catch (e: Exception) {
            tun.descriptor.close()
            throw e
        }
        return Bundle().apply {
            putString(HotspotWire.INTERFACE, tun.name)
            putParcelable(HotspotWire.DESCRIPTOR, tun.descriptor)
            putParcelable(HotspotWire.REQUEST, system.requestFor(tun.name))
            putString(HotspotWire.INET4, inet4)
            putString(HotspotWire.INET6, inet6)
        }
    }

    override fun start() {
        handler.post {
            if (lanes.isEmpty()) return@post
            wanted = true
            problem = null
            escapes.clear()
            turnOn()
        }
    }

    /** A hotspot that is already on keeps its old upstream, so it has to restart. */
    private fun turnOn() {
        if (!wanted) return
        if (tethered.isNotEmpty() && upstreamName in lanes.map { it.name } && WIFI in tethered.values) return report()
        if (tethered.isNotEmpty()) restart() else request()
    }

    /** The user and [guard] may both want this at the same moment; Android refuses a second request. */
    private fun restart() {
        stopAll()
        if (restarting) return
        restarting = true
        waitUntilOff(SystemClock.elapsedRealtime() + STOP_MS) { off ->
            restarting = false
            if (off) request() else if (wanted) fail(HotspotProblem.STUCK)
        }
    }

    private fun request() {
        if (!wanted || requesting || restarting) return
        requesting = true
        try {
            system.startHotspot(executor) { result ->
                handler.post {
                    requesting = false
                    if (result != 0 && wanted) fail(HotspotProblem.HOTSPOT_FAILED, result)
                }
            }
        } catch (e: Exception) {
            requesting = false
            fail(HotspotProblem.UNSUPPORTED)
        }
    }

    private fun fail(reason: HotspotProblem, code: Int = 0) {
        wanted = false
        problem = reason
        this.code = code
        report()
    }

    private fun waitUntilOff(deadline: Long, done: (Boolean) -> Unit) {
        when {
            tethered.isEmpty() -> handler.postDelayed({ done(true) }, RESTART_MS)
            SystemClock.elapsedRealtime() > deadline -> done(false)
            else -> handler.postDelayed({ waitUntilOff(deadline, done) }, 100)
        }
    }

    private fun stopAll() {
        for (type in SHARED_TYPES) runCatching { system.stopTethering(type) }
    }

    /** Traffic that leaves past Weave is worse than no traffic. */
    private fun guard() {
        if (lanes.isEmpty() || tethered.isEmpty() || upstream == null) return
        if (upstreamName in lanes.map { it.name }) return
        if (restarting) return stopAll()
        // It was on, so it comes back, this time behind Weave.
        wanted = true
        val now = SystemClock.elapsedRealtime()
        escapes.addLast(now)
        while (now - escapes.first() > ESCAPE_WINDOW_MS) escapes.removeFirst()
        if (escapes.size > MAX_ESCAPES) {
            stopAll()
            return fail(HotspotProblem.BYPASSED)
        }
        restart()
    }

    private fun report() {
        val state = Bundle().apply {
            putBoolean(HotspotWire.ON, tethered.isNotEmpty())
            putString(HotspotWire.UPSTREAM, upstreamName)
            putParcelableArrayList(HotspotWire.DEVICES, ArrayList(devices))
            putString(HotspotWire.PROBLEM, problem?.name)
            putInt(HotspotWire.CODE, code)
        }
        runCatching { events?.changed(state) }
    }

    override fun stop(): Boolean = onThread { close() }

    /** The interfaces go last: until the hotspot is off, they are what keeps its traffic in. */
    private fun close(): Boolean {
        wanted = false
        if (lanes.isEmpty()) return true
        if (tethered.isNotEmpty()) stopAll()
        val deadline = SystemClock.elapsedRealtime() + STOP_MS
        while (tethered.isNotEmpty() && SystemClock.elapsedRealtime() < deadline) Thread.sleep(50)
        if (tethered.isNotEmpty()) {
            fail(HotspotProblem.STUCK)
            return false
        }
        runCatching { system.prefer(false) }
        if (observing) runCatching { system.forget(tetherEvents) }
        observing = false
        for (lane in lanes) {
            runCatching { system.networkOf(lane.name)?.let(system::retire) }
            runCatching { system.connectivity.unregisterNetworkCallback(lane.keepAlive) }
            runCatching { lane.held?.close() }
        }
        lanes.clear()
        tethered = emptyMap()
        devices = emptyList()
        upstream = null
        upstreamName = null
        ownerDeath?.let { recipient -> runCatching { owner?.unlinkToDeath(recipient, 0) } }
        owner = null
        ownerDeath = null
        events = null
        return true
    }

    override fun wifi(): Bundle = onThread { runCatching(system::wifi).getOrDefault(Bundle()) }

    override fun setBlocked(macs: Array<String>): Boolean = onThread { runCatching { system.setBlocked(macs.toList()) }.getOrDefault(false) }

    /** `:vpn` is gone. The lane of this process still holds the traffic while the hotspot goes down. */
    private fun retire() {
        if (!close()) {
            // Leaving now would open the way past Weave.
            handler.postDelayed(::retire, RETRY_MS)
        } else if (exits) exitProcess(0)
    }

    override fun destroy() = onThread { retire() }

    private companion object {
        const val WIFI = 0
        /** Wi-Fi, USB, Bluetooth, NCM and Ethernet share one upstream. */
        val SHARED_TYPES = intArrayOf(WIFI, 1, 2, 4, 5)
        const val SETTLE_MS = 500L
        const val RESTART_MS = 800L
        const val STOP_MS = 6_000L
        const val KNOWN_MS = 3_000L
        const val RETRY_MS = 3_000L
        const val PUBLISH_MS = 8_000L
        const val ESCAPE_WINDOW_MS = 60_000L
        const val MAX_ESCAPES = 3
    }
}
