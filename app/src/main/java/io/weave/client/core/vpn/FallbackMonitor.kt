package io.weave.client.core.vpn

import android.content.Context
import android.util.Log
import io.weave.client.core.bridge.NativeBridge
import io.weave.client.core.control.CoreControlStatus
import io.weave.client.core.control.sustainedFailure
import io.weave.client.core.engine.ActiveMemberScanner
import io.weave.client.core.engine.LiveExitReader
import io.weave.client.core.engine.mihomoNodePrefix
import io.weave.client.data.FallbackStore
import io.weave.client.data.NodeFallback
import io.weave.client.domain.ConnectionState
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/** Only awake while a backup has been configured. No connectivity checks or wake locks. */
internal class FallbackMonitor(
    context: Context,
    private val scope: CoroutineScope,
    private val ready: () -> Boolean,
    private val updateNotification: () -> Unit,
    private val reload: () -> Unit,
) {
    private val store = FallbackStore(context)
    private var job: Job? = null
    private data class Offer(val token: String, val revision: Long)

    @Volatile private var pending: Offer? = null
    val offer: String? get() = pending?.takeIf { VpnRuntimeState.snapshot.value.isCurrentTun(it.revision) }?.token

    @Synchronized private fun publish(owner: Job, next: Offer?): Boolean {
        if (!owner.isActive || pending == next) return false
        pending = next
        return true
    }

    @Synchronized fun restart(request: String? = null) {
        if (request != null && request != offer) return
        job?.cancel()
        val previous = pending
        pending = null
        job = scope.launch {
            if (previous != null) updateNotification()
            val owner = checkNotNull(currentCoroutineContext()[Job])
            try {
                val plan = store.activePlan() ?: return@launch
                var manual = request?.startsWith(plan.token + ":") == true
                var attempted = false
                while (isActive) {
                    val session = VpnRuntimeState.snapshot.value
                    if (session.state != ConnectionState.CONNECTED) {
                        if (publish(owner, null)) updateNotification()
                        return@launch
                    }
                    val revision = session.revision
                    val failed = ready() && failing(plan, revision)
                    if (!failed) attempted = false
                    manual = manual && previous?.revision == revision
                    if (failed && (manual || plan.automatic && !attempted)) {
                        attempted = true
                        if (store.switch(plan, !manual, System.currentTimeMillis()) {
                                owner.isActive && ready() && VpnRuntimeState.snapshot.value.isCurrentTun(revision)
                            }) {
                            publish(owner, null)
                            reload()
                            return@launch
                        }
                    }
                    manual = false
                    val next = if (!failed) null else pending?.takeIf { it.revision == revision }
                        ?: Offer(plan.token + ":" + UUID.randomUUID(), revision)
                    if (publish(owner, next)) updateNotification()
                    withTimeoutOrNull(30_000) {
                        VpnRuntimeState.snapshot.first { it.revision != revision }
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                Log.w("WeaveFallback", "Backup unavailable: ${error.javaClass.simpleName}")
                if (publish(owner, null)) updateNotification()
            }
        }
    }

    private fun failing(plan: NodeFallback, revision: Long): Boolean {
        val session = VpnRuntimeState.snapshot.value
        if (!session.isCurrentTun(revision) || session.retainedConfiguration != null) return false
        val primary = plan.primary
        val selected = NativeBridge.queryGroup("DEFAULT")?.let(ActiveMemberScanner::scan)?.now
        if (selected != "node.${primary.subscriptionId}.${primary.nodeId}") return false
        val exit = LiveExitReader.read(NativeBridge::queryGroup) ?: return false
        if (!exit.coreName.startsWith(mihomoNodePrefix(primary.subscriptionId))) return false
        val rows = NativeBridge.control(null)?.let(CoreControlStatus::parse)?.nodes ?: return false
        return sustainedFailure(rows, exit.coreName, System.currentTimeMillis())
    }
}
