package io.weave.client.ui

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import io.weave.client.policy.PolicyPack
import io.weave.client.policy.PolicyPackIntegrity
import io.weave.client.ui.theme.WeaveTheme
import org.junit.Rule
import org.junit.Test

class PolicyPackBusyTest {
    @get:Rule val compose = createComposeRule()

    @Test fun controlsReturnWhenTheCurrentOperationFinishes() {
        val running = mutableStateOf(true)
        val pack = PolicyPack(id = "example", name = "Fixture", description = "", version = 1,
            source = "", rules = emptyList(), sha256 = "", integrity = PolicyPackIntegrity.UNSIGNED_REVIEW)
        compose.setContent { WeaveTheme {
            PolicyPackDialog(PolicyPackState(packs = listOf(pack), running = running.value),
                {}, { _, _ -> }, {}, {})
        } }
        val add = compose.onNodeWithText("导入 .weave-policy JSON")
        val delete = compose.onNodeWithText("删除")
        val toggle = compose.onNode(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Switch))
        listOf(add, toggle, delete).forEach { it.assertIsNotEnabled() }
        compose.runOnIdle { running.value = false }
        listOf(add, toggle, delete).forEach { it.assertIsEnabled() }
    }
}
