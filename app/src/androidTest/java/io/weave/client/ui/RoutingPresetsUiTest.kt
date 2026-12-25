package io.weave.client.ui

import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import io.weave.client.data.RoutingPreset
import io.weave.client.data.RoutingPresetSlot
import io.weave.client.data.RoutingPresetSnapshot
import io.weave.client.domain.AutomaticStrategy
import io.weave.client.domain.RoutingMode
import io.weave.client.domain.StrategyScope
import io.weave.client.domain.WeaveLanguage
import io.weave.client.ui.theme.WeaveTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class RoutingPresetsUiTest {
    @get:Rule val compose = createComposeRule()

    private val inUse = RoutingPreset(RoutingMode.RULE, true, AutomaticStrategy.entries.first(), StrategyScope.entries.first())
    private val other = inUse.copy(domesticDirect = false)
    private var saved: Pair<RoutingPresetSlot, RoutingPreset>? = null
    private var applied: RoutingPreset? = null
    private var closed = 0

    private fun show(slots: Map<RoutingPresetSlot, RoutingPreset>) = compose.setContent {
        androidx.compose.runtime.CompositionLocalProvider(LocalWeaveLanguage provides WeaveLanguage.SIMPLIFIED_CHINESE) {
            WeaveTheme {
                RoutingPresetsDialog(
                    load = { RoutingPresetSnapshot(inUse, slots, null, "epoch") },
                    save = { _, slot, preset -> saved = slot to preset },
                    apply = { _, preset, done -> applied = preset; done(null) },
                    close = { closed++ },
                )
            }
        }
    }

    @Test fun opensOnTheOtherPlanAndSwitchesOnlyToADifferentOne() {
        show(mapOf(RoutingPresetSlot.A to inUse, RoutingPresetSlot.B to other))
        compose.onNodeWithTag("preset-B").assertIsSelected()
        compose.onNodeWithText("已开启 → 未开启").assertExists()
        compose.onNodeWithTag("preset-save").assertDoesNotExist()
        compose.onNodeWithTag("preset-A").performClick()
        compose.onNodeWithTag("preset-apply").assertIsNotEnabled()
        compose.onNodeWithTag("preset-B").performClick()
        compose.onNodeWithTag("preset-apply").assertIsEnabled().performClick()
        compose.runOnIdle {
            assertEquals(other, applied)
            assertEquals(1, closed)
        }
    }

    @Test fun anEmptyPlanIsFilledByAnExplicitSave() {
        show(emptyMap())
        compose.onNodeWithTag("preset-A").performClick()
        compose.onNodeWithText("国内智能直连").performScrollTo().performClick()
        compose.onNodeWithText("未开启").performClick()
        compose.runOnIdle { assertEquals(null, saved) }
        compose.onNodeWithTag("preset-save").performScrollTo().performClick()
        compose.waitForIdle()
        compose.runOnIdle { assertEquals(RoutingPresetSlot.A to other, saved) }
        compose.onNodeWithTag("preset-save").assertDoesNotExist()
    }
}
