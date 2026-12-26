package io.weave.client.ui

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.test.platform.app.InstrumentationRegistry
import io.weave.client.R
import io.weave.client.core.vpn.GuardDevice
import io.weave.client.core.vpn.GuardEvent
import io.weave.client.core.vpn.Interruption
import io.weave.client.ui.theme.WeaveTheme
import kotlinx.coroutines.CompletableDeferred
import org.junit.Rule
import org.junit.Test

class GuardResumeStatusUiTest {
    @get:Rule val compose = createComposeRule()

    @Test fun resumingShowsCheckingRatherThanStaleBatteryExemption() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val owner = object : LifecycleOwner {
            val registry = LifecycleRegistry.createUnsafe(this)
            override val lifecycle: Lifecycle = registry
        }
        val pending = CompletableDeferred<Unit>()
        val finish = CompletableDeferred<Unit>()
        var reads = 0
        owner.registry.currentState = Lifecycle.State.RESUMED
        compose.setContent {
            CompositionLocalProvider(LocalLifecycleOwner provides owner) {
                WeaveTheme {
                    ConnectionGuardDialog(false, true, {}, {}, {}, readDevice = {
                        if (reads++ == 0) GuardDevice(restricted = false, idleExempt = true) else {
                            pending.complete(Unit)
                            finish.await()
                            GuardDevice(restricted = true, idleExempt = false)
                        }
                    })
                }
            }
        }

        // The clickable row merges its title and value onto its own tagged node.
        fun battery(label: Int) = compose.onNode(
            hasTestTag("guard-battery") and hasText(context.getString(label)),
        )
        battery(R.string.guard_exempt).performScrollTo().assertIsDisplayed()
        try {
            compose.runOnIdle { owner.registry.currentState = Lifecycle.State.CREATED }
            compose.runOnIdle { owner.registry.currentState = Lifecycle.State.RESUMED }
            compose.waitUntil(5_000) { pending.isCompleted }
            battery(R.string.guard_exempt).assertDoesNotExist()
            battery(R.string.guard_check).performScrollTo().assertIsDisplayed()
        } finally {
            finish.complete(Unit)
        }
        battery(R.string.guard_managed).performScrollTo().assertIsDisplayed()
        battery(R.string.guard_check).assertDoesNotExist()
    }

    @Test fun timelineShowsRecoveryAndKeepsUnknownLegacyDuration() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val events = listOf(
            GuardEvent(Interruption.NETWORK, 1_800_000_000_000L, 8_000, io.weave.client.core.vpn.RecoveryMethod.NETWORK),
            GuardEvent(Interruption.MEMORY, 1_799_000_000_000L),
        )
        compose.setContent {
            WeaveTheme { ConnectionGuardDialog(false, true, {}, {}, {}, readDevice = { GuardDevice(false, true, events) }) }
        }
        val recovery = context.getString(R.string.guard_path)
        val history = hasAnyAncestor(hasTestTag("guard-history"))
        compose.onNode(history and hasText("8.0 s · $recovery", substring = true)).performScrollTo().assertIsDisplayed()
        // The device header can itself read "Unknown · Android". Check the actual
        // timeline duration, not any product label containing the same word.
        val unknown = context.getString(R.string.library_unknown)
        compose.onNode(history and hasText(" · $unknown", substring = true)).performScrollTo().assertIsDisplayed()
    }

    @Test fun recentInterruptionsOpenToTheFullList() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val events = Interruption.entries.mapIndexed { index, reason -> GuardEvent(reason, 1_800_000_000_000L - index * 3_600_000L) }
        compose.setContent {
            WeaveTheme { ConnectionGuardDialog(false, true, {}, {}, {}, readDevice = { GuardDevice(false, true, events) }) }
        }
        compose.onNodeWithText(context.getString(R.string.guard_memory)).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText(context.getString(R.string.guard_unknown)).assertDoesNotExist()
        compose.onNodeWithText(context.getString(R.string.guard_all, events.size)).performScrollTo().performClick()
        compose.onNodeWithText(context.getString(R.string.guard_unknown)).performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("guard-history-all").assertDoesNotExist()
    }
}
