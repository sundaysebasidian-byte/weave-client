package io.weave.client.ui

import io.weave.client.data.RecoveryState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

internal sealed interface RecoveryCenterState {
    data object Loading : RecoveryCenterState
    data class Ready(val snapshot: RecoveryState) : RecoveryCenterState
    data object Unavailable : RecoveryCenterState
}

/** The UI can replace a read, but a refresh must not cancel an accepted clear operation. */
internal class RecoveryCenterOwner(
    private val scope: CoroutineScope,
    initial: RecoveryState,
    private val read: suspend () -> RecoveryState,
    private val clear: suspend () -> Unit,
    private val onClearCompleted: (verified: Boolean) -> Unit,
) {
    private val mutable = MutableStateFlow<RecoveryCenterState>(RecoveryCenterState.Ready(initial))
    val state = mutable.asStateFlow()
    private var readJob: Job? = null
    private var clearJob: Job? = null

    fun refresh() {
        if (clearJob?.isActive == true) return
        readJob?.cancel()
        mutable.value = RecoveryCenterState.Loading
        readJob = scope.launch { mutable.value = readForDisplay(read) }
    }

    fun clearSafeMode() {
        if (clearJob?.isActive == true || (state.value as? RecoveryCenterState.Ready)?.snapshot?.safeMode != true) return
        readJob?.cancel()
        mutable.value = RecoveryCenterState.Loading
        clearJob = scope.launch {
            val result = readForDisplay { clear(); read() }
            mutable.value = result
            onClearCompleted((result as? RecoveryCenterState.Ready)?.snapshot?.safeMode == false)
        }
    }

    private suspend fun readForDisplay(operation: suspend () -> RecoveryState): RecoveryCenterState {
        val result = try {
            RecoveryCenterState.Ready(operation())
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            RecoveryCenterState.Unavailable
        }
        currentCoroutineContext().ensureActive()
        return result
    }
}
