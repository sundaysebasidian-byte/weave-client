package io.weave.client.ui

import androidx.activity.compose.LocalActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.LocalSaveableStateRegistry
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewmodel.compose.viewModel
import java.util.UUID

/** The saved state holds only opaque slot IDs. Values and input keys stay in this Activity's VM. */
internal class ToolDrafts : ViewModel() {
    private class Slot(val inputs: Array<out Any?>, val value: Any)
    private val slots = mutableMapOf<String, Slot>()

    fun <T : Any> get(id: String, inputs: Array<out Any?>, create: () -> T): T {
        val slot = slots[id]
        if (slot != null && slot.inputs.contentEquals(inputs)) {
            // Each composition slot owns a fresh random ID and a single initializer type.
            @Suppress("UNCHECKED_CAST")
            return slot.value as T
        }
        remove(id)
        return create().also { slots[id] = Slot(inputs, it) }
    }

    fun remove(id: String) {
        (slots.remove(id)?.value as? AutoCloseable)?.close()
    }

    override fun onCleared() {
        slots.keys.toList().forEach(::remove)
    }
}

@Composable
internal fun <T : Any> rememberToolDraft(vararg inputs: Any?, create: () -> T): T {
    val owner: ToolDrafts = viewModel()
    val activity = LocalActivity.current
    val id = rememberSaveable(*inputs) { UUID.randomUUID().toString() }
    val value = remember(owner, id) { owner.get(id, inputs, create) }
    DisposableEffect(owner, id, activity) {
        onDispose {
            if (activity?.isChangingConfigurations != true) owner.remove(id)
        }
    }
    return value
}

/** Also block text field implementations from saving internal editing buffers. */
@Composable
internal fun PrivateInput(content: @Composable () -> Unit) {
    CompositionLocalProvider(LocalSaveableStateRegistry provides null, content = content)
}
