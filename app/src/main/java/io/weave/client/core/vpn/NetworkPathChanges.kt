package io.weave.client.core.vpn

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withTimeoutOrNull

/** Distinguish a real DHCP/DNS/MTU change from initial and repeated callbacks. */
internal class NetworkPathChanges<K, V> {
    private val snapshots = mutableMapOf<K, V>()
    @Synchronized fun changed(key: K, value: V): Boolean {
        val previous = snapshots.put(key, value)
        return previous != null && previous != value
    }
    @Synchronized fun remove(key: K) { snapshots.remove(key) }
    @Synchronized fun clear() { snapshots.clear() }
}

/** A returning interface can publish its two default routes in separate callbacks. */
internal class DualStackHandover<K : Any>(private val graceMillis: Long = 500L) {
    private var preferred: K? = null
    private var dualInterface: String? = null
    private var expectedInterface: String? = null
    private var resumeCheck: (() -> Boolean)? = null

    // Only consume a completion if a live check will sample the VPN route again.
    @Synchronized
    fun observe(network: K, name: String?, ipv4: Boolean, ipv6: Boolean): Boolean {
        val dual = ipv4 && ipv6 && !name.isNullOrEmpty()
        if (preferred != network) {
            expectedInterface = dualInterface?.takeIf { it == name && (ipv4 xor ipv6) }
            resumeCheck = null
            preferred = network
        }
        dualInterface = name.takeIf { dual }
        if (name == expectedInterface && (ipv4 xor ipv6)) return false

        val completed = dual && name == expectedInterface && resumeCheck?.invoke() == true
        expectedInterface = null
        resumeCheck = null
        return completed
    }

    suspend fun awaitSecondRoute(network: K, current: () -> Boolean): Boolean {
        val context = currentCoroutineContext()
        val signal: CompletableDeferred<Unit>
        val resume: () -> Boolean
        synchronized(this) {
            if (expectedInterface == null || preferred != network) return false
            signal = CompletableDeferred()
            resume = { context.isActive && current() && signal.complete(Unit) }
            resumeCheck = resume
        }
        try {
            withTimeoutOrNull(graceMillis) { signal.await() }
        } finally {
            synchronized(this) {
                if (resumeCheck === resume) {
                    expectedInterface = null
                    resumeCheck = null
                }
            }
        }
        return true
    }

    @Synchronized
    fun clear() {
        preferred = null
        dualInterface = null
        expectedInterface = null
        resumeCheck = null
    }
}
