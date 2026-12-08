package io.weave.client.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import io.weave.client.domain.RoutingMode
import io.weave.client.domain.WeaveLanguage
import io.weave.client.ui.theme.WeaveTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

@OptIn(ExperimentalTestApi::class)
class ModeDialAccessibilityRegressionTest {
    @get:Rule val compose = createComposeRule()

    @Test fun dialGroupIsLocalizedAndRapidActionsSubmitOnlyOneChange() {
        val changes = mutableListOf<RoutingMode>()
        showModeChip { changes.add(it) }
        val chip = compose.onNodeWithTag("home-mode-chip")
        chip.performClick()
        compose.onNodeWithContentDescription("Routing mode").assertIsDisplayed()
        val direct = compose.onNode(directAction())
        val select = requireNotNull(direct.fetchSemanticsNode().config[SemanticsActions.OnClick].action)
        compose.mainClock.autoAdvance = false
        try {
            compose.runOnIdle {
                select()
                select()
                assertEquals(listOf(RoutingMode.DIRECT), changes)
            }
            // Reopen on the next frames, without waiting for a timer or an exit animation.
            compose.mainClock.advanceTimeBy(32)
            compose.onNodeWithTag("home-mode-selector").assertDoesNotExist()
            chip.performClick()
        } finally {
            compose.mainClock.autoAdvance = true
        }
        compose.onNode(hasText("Global") and hasClickAction()).performClick()
        compose.runOnIdle { assertEquals(listOf(RoutingMode.DIRECT, RoutingMode.GLOBAL), changes) }
    }

    @Test fun touchingAnArcChoiceThenDraggingCannotSubmitAnotherChoice() =
        assertOneSelectionPerOpening(compact = false, direction = LayoutDirection.Ltr)

    @Test fun touchingACompactChoiceThenDraggingInRtlCannotSubmitAnotherChoice() =
        assertOneSelectionPerOpening(compact = true, direction = LayoutDirection.Rtl)

    private fun assertOneSelectionPerOpening(compact: Boolean, direction: LayoutDirection) {
        val changes = mutableListOf<RoutingMode>()
        showModeChip(direction, if (compact) 1.4f else 1f) { changes.add(it) }
        val chip = compose.onNodeWithTag("home-mode-chip")
        val dial = compose.onNodeWithTag("home-mode-selector")
        chip.performClick()
        dial.assertIsDisplayed()
        val tap = compose.onNode(directAction()).fetchSemanticsNode().boundsInRoot.center -
            dial.fetchSemanticsNode().boundsInRoot.topLeft
        compose.mainClock.autoAdvance = false
        val sign = if (direction == LayoutDirection.Rtl) -1 else 1
        try {
            dial.performTouchInput {
                // Tap Direct and drag toward Global in one physical input batch, without a new opening.
                click(tap)
                swipe(center, center + Offset(-sign * width * 0.36f, 0f), durationMillis = 80)
            }
            compose.runOnIdle { assertEquals(listOf(RoutingMode.DIRECT), changes) }
        } finally {
            compose.mainClock.autoAdvance = true
        }

        // The same direction still selects Global on the next opening.
        compose.waitUntil(4_000) {
            compose.onAllNodes(hasTestTag("home-mode-selector")).fetchSemanticsNodes().isEmpty()
        }
        chip.performClick()
        dial.performTouchInput {
            swipe(center, center + Offset(-sign * width * 0.36f, 0f), durationMillis = 80)
        }
        compose.runOnIdle { assertEquals(listOf(RoutingMode.DIRECT, RoutingMode.GLOBAL), changes) }
    }

    private fun directAction() =
        hasText(localizeWeaveText(RoutingMode.DIRECT.label, WeaveLanguage.ENGLISH)) and hasClickAction()

    private fun showModeChip(
        direction: LayoutDirection = LayoutDirection.Ltr,
        fontScale: Float = 1f,
        onChoose: (RoutingMode) -> Unit,
    ) {
        compose.setContent { DialFixture(direction, fontScale, onChoose) }
    }

    @Composable
    private fun DialFixture(direction: LayoutDirection, fontScale: Float, onChoose: (RoutingMode) -> Unit) {
        CompositionLocalProvider(
            LocalWeaveLanguage provides WeaveLanguage.ENGLISH,
            LocalLayoutDirection provides direction,
            LocalDensity provides Density(LocalDensity.current.density, fontScale),
        ) {
            WeaveTheme {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    ModeChip(RoutingMode.RULE, onChoose)
                }
            }
        }
    }
}
