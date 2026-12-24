package io.weave.client.core.hotspot

import android.annotation.SuppressLint
import android.annotation.TargetApi
import android.content.Context
import android.content.ContextWrapper
import android.net.ConnectivityManager
import android.net.LinkAddress
import android.net.LinkProperties
import android.net.MacAddress
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.NetworkSpecifier
import android.net.TetheringInterface
import android.net.TetheringManager
import android.net.wifi.WifiManager
import android.os.Bundle
import android.os.IBinder
import android.os.ParcelFileDescriptor
import android.os.Process
import android.system.Os
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Modifier
import java.net.InetAddress
import java.util.concurrent.Executor

/**
 * System calls that need the shell's permissions. Everything here runs in the helper process, which
 * is started by `app_process` and therefore not subject to the hidden API list. Missing methods and
 * refusals surface as exceptions; the helper turns them into a reason that the app can show.
 */
@SuppressLint("PrivateApi", "DiscouragedPrivateApi", "SoonBlockedPrivateApi", "WrongConstant")
@TargetApi(36)
internal class HotspotSystem {
    /** Services check that the package they are told belongs to the calling UID. */
    private class ShellContext(base: Context) : ContextWrapper(base) {
        override fun getPackageName() = SHELL
        override fun getOpPackageName() = SHELL
        override fun getApplicationContext(): Context = this
        override fun getAttributionSource() =
            android.content.AttributionSource.Builder(Process.myUid()).setPackageName(SHELL).build()
    }

    private val context: Context = run {
        val type = Class.forName("android.app.ActivityThread")
        val thread = type.getMethod("currentActivityThread").invoke(null) ?: type.getMethod("systemMain").invoke(null)
        val system = type.getMethod("getSystemContext").invoke(thread) as Context
        ShellContext(system.createPackageContext(SHELL, 0))
    }

    private fun <T : Any> service(name: String): T {
        @Suppress("UNCHECKED_CAST")
        val manager = checkNotNull(context.getSystemService(name)) { "No $name service" } as T
        // Managers remember the context that created them, which carries the wrong package.
        var type: Class<*>? = manager.javaClass
        while (type != null && type != Any::class.java) {
            for (field in type.declaredFields) {
                if (Modifier.isStatic(field.modifiers) || !Context::class.java.isAssignableFrom(field.type)) continue
                runCatching { field.isAccessible = true; field.set(manager, context) }
            }
            type = type.superclass
        }
        return manager
    }

    val connectivity: ConnectivityManager by lazy { service(Context.CONNECTIVITY_SERVICE) }
    private val tethering: TetheringManager by lazy { service("tethering") }
    private val testNetworks: Any by lazy { service("test_network") }
    private val wifi: WifiManager by lazy { service(Context.WIFI_SERVICE) }

    private fun call(target: Any, name: String, types: Array<Class<*>>, vararg args: Any?): Any? = try {
        target.javaClass.getMethod(name, *types).invoke(target, *args)
    } catch (e: InvocationTargetException) {
        throw e.targetException
    }

    class Tun(val name: String, val descriptor: ParcelFileDescriptor)

    fun createTun(addresses: List<String>): Tun {
        val constructor = LinkAddress::class.java.getDeclaredConstructor(InetAddress::class.java, Int::class.javaPrimitiveType)
        constructor.isAccessible = true
        val links = addresses.map { text ->
            val (host, prefix) = text.split('/')
            constructor.newInstance(InetAddress.getByName(host), prefix.toInt())
        }
        val created = checkNotNull(call(testNetworks, "createTunInterface", arrayOf(Collection::class.java), links))
        val none = emptyArray<Class<*>>()
        return Tun(
            call(created, "getInterfaceName", none) as String,
            call(created, "getFileDescriptor", none) as ParcelFileDescriptor,
        )
    }

    /** Android removes the network when the process behind [owner] dies. */
    fun publish(name: String, dns: List<String>, owner: IBinder) {
        val link = LinkProperties().apply {
            interfaceName = name
            setDnsServers(dns.map(InetAddress::getByName))
        }
        call(testNetworks, "setupTestNetwork",
            arrayOf(LinkProperties::class.java, Boolean::class.javaPrimitiveType!!, IBinder::class.java), link, false, owner)
    }

    fun retire(network: Network) {
        call(testNetworks, "teardownTestNetwork", arrayOf(Network::class.java), network)
    }

    /** Names one interface, so that a request for one cannot be satisfied by the other. */
    fun requestFor(name: String): NetworkRequest = NetworkRequest.Builder().clearCapabilities()
        .addTransportType(TRANSPORT_TEST).addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_RESTRICTED)
        .setNetworkSpecifier(Class.forName("android.net.TestNetworkSpecifier").getConstructor(String::class.java)
            .newInstance(name) as NetworkSpecifier)
        .build()

    @Suppress("DEPRECATION")
    fun networkOf(name: String): Network? =
        connectivity.allNetworks.firstOrNull { connectivity.getLinkProperties(it)?.interfaceName == name }

    /** The hotspot leaves through the interfaces above only while this is set. */
    fun prefer(on: Boolean) {
        call(tethering, "setPreferTestNetworks", arrayOf(Boolean::class.javaPrimitiveType!!), on)
    }

    /** The callback also receives the hidden events below, which have no typed counterpart in the SDK. */
    abstract class Events : TetheringManager.TetheringEventCallback {
        final override fun onTetheredInterfacesChanged(interfaces: Set<TetheringInterface>) =
            onInterfaces(interfaces.associate { it.getInterface() to it.type })

        @Suppress("unused") // overrides a hidden default method
        fun onUpstreamChanged(network: Network?) = onUpstream(network)

        @Suppress("unused") // overrides a hidden default method
        fun onClientsChanged(clients: Collection<*>) = onDevices(clients.mapNotNull { it?.let(::device) })

        abstract fun onInterfaces(types: Map<String, Int>)
        abstract fun onUpstream(network: Network?)
        abstract fun onDevices(devices: List<Bundle>)

        private fun device(client: Any): Bundle? = runCatching {
            fun read(target: Any, name: String) = target.javaClass.getMethod(name).invoke(target)
            val addresses = (read(client, "getAddresses") as List<*>).filterNotNull()
            Bundle().apply {
                putString(HotspotWire.MAC, read(client, "getMacAddress")?.toString())
                putString(HotspotWire.NAME, addresses.firstNotNullOfOrNull { read(it, "getHostname") as? String })
                putString(HotspotWire.ADDRESS, addresses.firstNotNullOfOrNull {
                    (read(it, "getAddress") as LinkAddress).address.hostAddress
                })
            }
        }.getOrNull()
    }

    fun observe(executor: Executor, events: Events) = tethering.registerTetheringEventCallback(executor, events)
    fun forget(events: Events) = tethering.unregisterTetheringEventCallback(events)

    fun startHotspot(executor: Executor, result: (Int) -> Unit) {
        val request = TetheringManager.TetheringRequest.Builder(TetheringManager.TETHERING_WIFI).build()
        tethering.startTethering(request, executor, object : TetheringManager.StartTetheringCallback {
            override fun onTetheringStarted() = result(0)
            override fun onTetheringFailed(error: Int) = result(error)
        })
    }

    fun stopTethering(type: Int) {
        call(tethering, "stopTethering", arrayOf(Int::class.javaPrimitiveType!!), type)
    }

    private fun softAp(): Any = checkNotNull(call(wifi, "getSoftApConfiguration", emptyArray()))

    fun wifi(): Bundle = Bundle().apply {
        val saved = softAp()
        fun read(name: String) = call(saved, name, emptyArray())
        @Suppress("DEPRECATION")
        putString(HotspotWire.SSID, read("getSsid") as? String)
        putString(HotspotWire.PASSPHRASE, read("getPassphrase") as? String)
        putInt(HotspotWire.SECURITY, read("getSecurityType") as Int)
        putStringArray(HotspotWire.BLOCKED, (read("getBlockedClientList") as List<*>).map { it.toString() }.toTypedArray())
    }

    fun setBlocked(macs: List<String>): Boolean {
        val saved = softAp()
        val type = Class.forName("android.net.wifi.SoftApConfiguration\$Builder")
        val builder = type.getConstructor(saved.javaClass).newInstance(saved)
        type.getMethod("setBlockedClientList", List::class.java).invoke(builder, macs.map(MacAddress::fromString))
        val next = type.getMethod("build").invoke(builder)
        return call(wifi, "setSoftApConfiguration", arrayOf(saved.javaClass), next) as Boolean
    }

    companion object {
        /**
         * The shell account has every permission that is needed, and system services expect the shell
         * package to come from it. Linux keeps the account per thread, so each thread that calls the
         * system has to do this.
         */
        fun becomeShell() {
            if (Process.myUid() != 0) return
            Os.setgid(Process.SHELL_UID)
            Os.setuid(Process.SHELL_UID)
        }

        const val SHELL = "com.android.shell"
        private const val TRANSPORT_TEST = 7
    }
}
