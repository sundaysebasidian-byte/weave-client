package io.weave.client.ui

import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.LocalSaveableStateRegistry
import androidx.compose.runtime.saveable.SaveableStateRegistry
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import io.weave.client.core.diagnostics.ConnectionDiagnosis
import io.weave.client.core.diagnostics.DiagnosisStep
import io.weave.client.domain.NetworkPreferences
import io.weave.client.domain.RoutingMode
import io.weave.client.routing.NetworkProfiles
import io.weave.client.ui.theme.WeaveTheme
import kotlinx.coroutines.awaitCancellation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class ToolRestorationTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun lockDisposesThePageButRestoresSaveableStateOnlyAfterAuthentication() {
        val restoration = StateRestorationTester(compose)
        lateinit var locked: MutableState<Boolean>
        lateinit var page: MutableState<String>
        lateinit var selection: MutableState<Int>
        lateinit var secret: MutableState<String>
        var mounted = false
        restoration.setContent {
            locked = remember { mutableStateOf(true) }
            LockableContent(locked.value, lockScreen = { androidx.compose.material3.Text("Locked") }) {
                DisposableEffect(Unit) {
                    mounted = true
                    onDispose { mounted = false }
                }
                page = rememberSaveable { mutableStateOf("Home") }
                selection = rememberSaveable { mutableStateOf(0) }
                secret = rememberToolDraft { mutableStateOf("") }
                androidx.compose.material3.Text("${page.value} ${selection.value}")
            }
        }
        fun unlock() {
            compose.onNodeWithText("Locked").assertIsDisplayed()
            compose.onNodeWithText("History 7").assertDoesNotExist()
            compose.runOnIdle {
                assertFalse(mounted)
                locked.value = false
            }
        }
        unlock()
        compose.runOnIdle {
            page.value = "History"
            selection.value = 7
            secret.value = "fixture-only"
        }
        compose.onNodeWithText("History 7").assertIsDisplayed()
        compose.runOnIdle { locked.value = true }
        unlock()
        compose.onNodeWithText("History 7").assertIsDisplayed()
        compose.runOnIdle { assertEquals("", secret.value) }
        restoration.emulateSavedInstanceStateRestore()
        unlock()
        compose.onNodeWithText("History 7").assertIsDisplayed()
        compose.runOnIdle { locked.value = true }
        restoration.emulateSavedInstanceStateRestore()
        unlock()
        compose.onNodeWithText("History 7").assertIsDisplayed()
    }

    @Test fun activityRecreationRetainsAnOpenToolAndItsPrivateDraftUntilDismissal() {
        val scenario = compose.activityRule.scenario
        lateinit var open: MutableState<Boolean>
        lateinit var password: MutableState<String>
        fun render() {
            scenario.onActivity { activity ->
                activity.setContent {
                    open = rememberSaveable { mutableStateOf(false) }
                    if (open.value) password = rememberToolDraft { mutableStateOf("") }
                }
            }
            compose.waitForIdle()
        }
        render()
        compose.runOnIdle { open.value = true }
        compose.runOnIdle { password.value = "fixture-only" }
        scenario.recreate()
        render()
        compose.runOnIdle {
            assertTrue(open.value)
            assertEquals("fixture-only", password.value)
            open.value = false
        }
        compose.runOnIdle { open.value = true }
        compose.runOnIdle { assertEquals("", password.value) }
    }

    @Test fun resolverDomainDoesNotEnterSavedStateThroughTheTextField() {
        lateinit var registry: SaveableStateRegistry
        compose.setContent {
            registry = requireNotNull(LocalSaveableStateRegistry.current)
            rememberSaveable { "public-marker" }
            WeaveTheme { Column { ResolverRules(NetworkProfiles()) {} } }
        }
        val domain = "private.example.com"
        val field = compose.onNode(hasSetTextAction())
        field.performTextReplacement(domain)
        assertEquals(domain, field.fetchSemanticsNode().config[SemanticsProperties.EditableText].text)
        compose.runOnIdle {
            val saved = registry.performSave().toString()
            assertTrue(saved.contains("public-marker"))
            assertFalse(saved.contains(domain))
        }
    }

    @Test fun diagnosticsRetainOnlyTheCurrentConnectionResultWithoutRepeatingChecks() {
        val scenario = compose.activityRule.scenario
        val connected = mutableStateOf(true)
        val revision = mutableStateOf(1L)
        val dark = mutableStateOf(false)
        val ok = DiagnosisStep(DiagnosisStep.State.OK, 20)
        var checks = 0
        fun render() {
            scenario.onActivity { activity ->
                activity.setContent {
                    WeaveTheme(darkTheme = dark.value) {
                        DiagnosisPathCard(connected.value, check = {
                            checks++
                            ConnectionDiagnosis(true, ok, "Match", listOf("NODE"), ConnectionDiagnosis.Exit.PROXY, ok, ok, true)
                        }, onOpenDetails = {}, connectionRevision = revision.value)
                    }
                }
            }
            compose.waitForIdle()
        }
        render()
        val run = compose.onNodeWithTag("path-node")
        val verdict = compose.onNodeWithTag("path-verdict")
        run.performClick()
        verdict.assertIsDisplayed()
        compose.runOnIdle { dark.value = true }
        verdict.assertIsDisplayed()
        scenario.recreate()
        render()
        verdict.assertIsDisplayed()
        compose.runOnIdle {
            assertEquals(1, checks)
            revision.value++
        }
        verdict.assertDoesNotExist()
        run.performClick()
        verdict.assertIsDisplayed()
        compose.runOnIdle { connected.value = false }
        verdict.assertDoesNotExist()
        compose.runOnIdle { connected.value = true }
        verdict.assertDoesNotExist()
        compose.runOnIdle { assertEquals(2, checks) }
    }

    @Test fun changingTunnelsCancelsTheCheckAndSavedStateCannotRestoreItsReplacement() {
        val restore = StateRestorationTester(compose)
        val revision = mutableStateOf(1L)
        var cancelled = false
        var checks = 0
        restore.setContent {
            WeaveTheme {
                DiagnosisPathCard(true, check = {
                    checks++
                    if (checks == 1) {
                        try { awaitCancellation() } finally { cancelled = true }
                    }
                    error("Fixture failure")
                }, onOpenDetails = {}, connectionRevision = revision.value)
            }
        }
        val run = compose.onNodeWithTag("path-node")
        val verdict = compose.onNodeWithTag("path-verdict")
        run.performClick()
        compose.runOnIdle {
            assertEquals(1, checks)
            revision.value++
        }
        compose.runOnIdle { assertTrue(cancelled) }
        verdict.assertDoesNotExist()
        run.performClick()
        verdict.assertIsDisplayed()
        restore.emulateSavedInstanceStateRestore()
        verdict.assertDoesNotExist()
        compose.runOnIdle { assertEquals(2, checks) }
    }

    @Test fun routeLensRetainsTheQueryAcrossSavedStateRecreation() {
        val restore = StateRestorationTester(compose)
        restore.setContent {
            WeaveTheme {
                RouteLensDialog(emptyList(), RoutingMode.RULE, null, NetworkPreferences(), emptyList(), {})
            }
        }
        compose.onNodeWithTag("route-lens-options").performClick()
        val domain = compose.onNodeWithTag("route-lens-domain")
        domain.performTextReplacement("route.example.com")
        restore.emulateSavedInstanceStateRestore()
        assertEquals("route.example.com", domain.fetchSemanticsNode().config[SemanticsProperties.EditableText].text)
    }

    @Test fun savedInstanceStateAloneCannotRecoverPasswordsOrLaunchRequests() {
        val restore = StateRestorationTester(compose)
        var launches = 0
        lateinit var form: SubscriptionImportDraft
        lateinit var password: MutableState<String>
        restore.setContent {
            password = rememberToolDraft { mutableStateOf("") }
            val draft = rememberToolDraft { SubscriptionImportDraft() }
            form = draft
            RememberImportForm(draft, canRestore = { true })
            androidx.compose.runtime.LaunchedEffect(draft.startWith) {
                if (draft.consume(ImportEntry.FILE)) launches++
            }
            androidx.compose.runtime.SideEffect {
                if (password.value.isEmpty() && launches == 0) {
                    password.value = "fixture-only"
                    draft.open(ImportEntry.FILE)
                    draft.name = "Unit"
                    draft.text = "https://example.com/sub"
                }
            }
        }
        compose.runOnIdle { assertTrue(password.value.isNotEmpty()) }
        restore.emulateSavedInstanceStateRestore()
        compose.runOnIdle {
            assertTrue(form.visible)
            assertEquals("Unit", form.name)
            assertEquals("", form.text)
            assertEquals(1, launches)
            assertEquals("", password.value)
        }
    }
}
