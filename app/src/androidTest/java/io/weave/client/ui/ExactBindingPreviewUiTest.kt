package io.weave.client.ui

import androidx.compose.ui.res.stringResource
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollToNode
import io.weave.client.R
import io.weave.client.domain.RouteKind
import io.weave.client.domain.RouteTarget
import io.weave.client.subscription.ExactNodeReview
import io.weave.client.ui.theme.WeaveTheme
import org.junit.Rule
import org.junit.Test

class ExactBindingPreviewUiTest {
    @get:Rule val compose = createComposeRule()

    @Test fun ninthSourceShowsItsOwnBindingsWithoutEditing() {
        val entries = List(9) { i -> ExactNodeReview.Origin("s$i", "Provider $i", "Same node",
            ExactNodeReview.TagIdentity("n", "epoch", "rev", null, 0L)) }
        val target = RouteTarget(RouteKind.FIXED, "", "s8", "n")
        val refs = ExactNodeBindings("epoch", setOf("s8/n"), target, sequenceOf(target))
        lateinit var status: String
        compose.setContent { WeaveTheme {
            status = listOf(stringResource(R.string.exact_bindings_favorite), stringResource(R.string.exact_bindings_default),
                stringResource(R.string.exact_bindings_app)).joinToString(" · ")
            ExactBindingPreview(entries, refs, close = {}, edit = { error("Viewing must not open the editor") })
        } }
        compose.onNodeWithTag("exact-origin-list").performScrollToNode(hasText(status))
        compose.onNodeWithText(status).assertIsDisplayed()
        compose.onNodeWithText("Provider 8").assertIsDisplayed()
    }
}
