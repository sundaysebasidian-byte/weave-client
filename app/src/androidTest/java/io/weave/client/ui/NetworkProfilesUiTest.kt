package io.weave.client.ui

import android.content.res.Configuration
import android.graphics.Bitmap
import androidx.compose.ui.platform.LocalResources
import io.weave.client.domain.WeaveLanguage
import java.util.Locale
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Surface
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import io.weave.client.R
import io.weave.client.apps.InstalledApp
import io.weave.client.domain.NetworkPreferences
import io.weave.client.domain.WeavePalette
import io.weave.client.routing.NetworkProfiles
import io.weave.client.ui.theme.WeaveTheme
import java.io.File
import org.junit.Rule
import org.junit.Test

class NetworkProfilesUiTest {
    @get:Rule val compose = createComposeRule()
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Test fun sceneControlsFitOnANarrowScreenAndWholeRowToggles() = verifyScene(Locale.ENGLISH, WeaveLanguage.ENGLISH)

    @Test fun chineseSceneLayoutFits() = verifyScene(Locale.SIMPLIFIED_CHINESE, WeaveLanguage.SIMPLIFIED_CHINESE)

    private fun verifyScene(locale: Locale, language: WeaveLanguage) {
        val resources = context.createConfigurationContext(Configuration(context.resources.configuration).apply {
            setLocale(locale)
        }).resources
        compose.setContent {
            CompositionLocalProvider(LocalWeaveLanguage provides language, LocalResources provides resources) {
                WeaveTheme(palette = WeavePalette.MINIMAL_LIGHT) {
                    var model by remember { mutableStateOf(NetworkProfiles()) }
                    Surface(Modifier.width(360.dp).height(580.dp).testTag("example")) {
                        Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            SceneSettings(NetworkPreferences(), false, model) { model = it }
                        }
                    }
                }
            }
        }
        val label = resources.getString(R.string.net_scene_active)
        compose.onNodeWithText(label).assertIsOff().performClick().assertIsOn()
        compose.onNodeWithText(resources.getString(R.string.net_interval)).assertIsDisplayed()
        if (InstrumentationRegistry.getArguments().getString("weaveSceneCapture") == "true") {
            val image = compose.onNodeWithTag("example").captureToImage()
            File(context.getExternalFilesDir(null), "scene-${locale.language}.png").outputStream().use {
                image.asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, 100, it)
            }
        }
        compose.onNodeWithText(resources.getString(R.string.net_interval)).performClick()
        compose.onNodeWithText("300 s").performClick()
        compose.onNodeWithText("300 s").assertIsDisplayed()
        compose.onNodeWithText(resources.getString(R.string.net_cell)).performClick()
        compose.onNodeWithText(label).assertIsOff()
        compose.onNodeWithText(resources.getString(R.string.net_wifi)).performClick()
        compose.onNodeWithText("300 s").assertIsDisplayed()
    }

    @Test fun appCategoryAndQueryChooseOnlyVisibleRows() {
        val apps = listOf("Alpha", "Beta", "Gamma", "Alpha Photo").mapIndexed { index, label ->
            io.weave.client.apps.InstalledApp("org.example.app$index", label, "A", 0L,
                category = if (index == 3) 3 else 0)
        }
        val catalog = apps + List(1_024) { index ->
            io.weave.client.apps.InstalledApp("org.example.extra$index", "App $index", "A", 0L, category = 3)
        }
        var batch = emptyList<io.weave.client.apps.InstalledApp>()
        compose.setContent {
            WeaveTheme(palette = WeavePalette.MINIMAL_LIGHT) {
                AppPickerDialog(catalog, {}, {}, onBatch = { batch = it })
            }
        }
        compose.onNodeWithTag("app-batch").assertDoesNotExist()
        compose.onNodeWithTag("app-category-0").performClick()
        compose.onNodeWithTag("app-batch").performClick()
        compose.runOnIdle { org.junit.Assert.assertEquals(apps.take(3), batch) }
        compose.onNode(hasSetTextAction()).performTextInput("Alpha")
        compose.waitUntil(5000) { compose.onAllNodesWithText("Alpha").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("app-batch").assertDoesNotExist()
        compose.onNodeWithText("Alpha Photo").assertDoesNotExist()
    }

    @Test fun appPickerRefreshDoesNotExpandBatchScopeWhenCategoryDisappears() {
        val games = listOf(InstalledApp("fixture.game", "Match Game", "G", 0, category = 0))
        val others = listOf(
            InstalledApp("fixture.photo", "Match Photo", "P", 0, category = 3),
            InstalledApp("fixture.camera", "Match Camera", "C", 0, category = 3),
            InstalledApp("fixture.extra", "Other", "O", 0, category = 3),
        )
        var catalog by mutableStateOf(games + others)
        var batch = emptyList<InstalledApp>()
        compose.setContent {
            WeaveTheme(palette = WeavePalette.MINIMAL_LIGHT) {
                AppPickerDialog(catalog, {}, {}, onBatch = { batch = it })
            }
        }
        compose.onNodeWithTag("app-category-0").performClick()
        compose.onNode(hasSetTextAction()).performTextInput("Match")
        compose.onNodeWithText("Match Game").assertIsDisplayed()

        compose.runOnIdle { catalog = others }
        compose.onNodeWithTag("app-batch").assertDoesNotExist()
        compose.onNodeWithText("Match Photo").assertDoesNotExist()
        compose.onNodeWithTag("app-category-0").assertIsSelected()

        compose.runOnIdle { catalog = games + others }
        compose.onNodeWithText("Match Game").assertIsDisplayed()
        compose.onNodeWithText("Match Camera").assertDoesNotExist()

        compose.runOnIdle { catalog = others }
        compose.onNodeWithTag("app-category-null").performClick()
        compose.onNodeWithTag("app-batch").performClick()
        compose.runOnIdle { org.junit.Assert.assertEquals(others.take(2), batch) }
    }

    @Test fun appPickerBackspaceUsesCurrentCatalogForBatch() {
        val apps = List(4096) { InstalledApp("fixture.$it", "Editor $it", "E", 0) }
        var catalog by mutableStateOf(apps)
        var batch = emptyList<InstalledApp>()
        compose.setContent {
            WeaveTheme(palette = WeavePalette.MINIMAL_LIGHT) {
                AppPickerDialog(catalog, {}, {}, onBatch = { batch = it })
            }
        }
        fun search(term: String, first: String) {
            compose.onNode(hasSetTextAction()).performTextReplacement(term)
            compose.waitUntil(5000) { compose.onAllNodesWithText(first).fetchSemanticsNodes().isNotEmpty() }
        }
        search("editor 31", "Editor 31")
        search("editor 317", "Editor 317")
        search("editor 31", "Editor 31")
        compose.onNodeWithTag("app-batch").performClick()
        compose.runOnIdle {
            org.junit.Assert.assertEquals(apps.filter { it.label.startsWith("Editor 31") }, batch)
            catalog = apps.filterNot { it.label.startsWith("Editor 31") } +
                InstalledApp("fixture.new", "Editor 31 New", "E", 0)
        }
        compose.waitUntil(5000) {
            compose.onAllNodesWithText("Editor 31 New").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithTag("app-batch").assertDoesNotExist()
        compose.onNodeWithText("Editor 31").assertDoesNotExist()
    }

    @Test fun appPickerResetsToFirstResultWhenQueryOrCategoryChanges() {
        val catalog = List(64) { index ->
            io.weave.client.apps.InstalledApp(
                "org.example.scrollapp$index", "Catalog app $index", "A", 0L,
                category = if (index % 2 == 0) 0 else 3,
            )
        }
        compose.setContent {
            WeaveTheme(palette = WeavePalette.MINIMAL_LIGHT) {
                AppPickerDialog(catalog, {}, {}, onBatch = {})
            }
        }
        val list = compose.onNodeWithTag("app-picker-results")
        compose.onNodeWithText("Catalog app 0").assertIsDisplayed()
        list.performScrollToIndex(41)
        compose.onNodeWithText("Catalog app 41").assertIsDisplayed()

        // Every package key survives this search, including the old first-visible row.
        compose.onNode(hasSetTextAction()).performTextInput("Catalog")
        compose.onNodeWithText("Catalog app 0").assertIsDisplayed()

        list.performScrollToIndex(41)
        compose.onNodeWithText("Catalog app 41").assertIsDisplayed()
        // The old top row is in this category as well. It must not anchor the result viewport.
        compose.onNodeWithTag("app-category-3").performClick()
        compose.onNodeWithText("Catalog app 1").assertIsDisplayed()
    }

    @Test fun remoteControlCanSelectAnAdjacentDestination() {
        var picked = Destination.HOME
        compose.setContent {
            val input = androidx.compose.ui.platform.LocalInputModeManager.current
            LaunchedEffect(input) { input.requestInputMode(androidx.compose.ui.input.InputMode.Keyboard) }
            WeaveTheme(palette = WeavePalette.MINIMAL_LIGHT) {
                TelevisionNavigation(Destination.entries, Destination.HOME) { picked = it }
            }
        }
        compose.waitUntil(5000) {
            compose.onAllNodes(hasTestTag("navigation-tab-HOME") and isFocused()).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithTag("navigation-tab-HOME").assertIsFocused().performKeyInput {
            pressKey(androidx.compose.ui.input.key.Key.DirectionRight)
        }
        compose.onNodeWithTag("navigation-tab-ROUTES").assertIsFocused().performKeyInput {
            pressKey(androidx.compose.ui.input.key.Key.DirectionCenter)
        }
        compose.runOnIdle { org.junit.Assert.assertEquals(Destination.ROUTES, picked) }
    }

    @Test fun horizontalGestureAndTapShareOneUnsavedDraft() {
        compose.setContent {
            WeaveTheme(palette = WeavePalette.MINIMAL_LIGHT) { NetworkProfilesScreen(NetworkPreferences()) {} }
        }
        compose.waitUntil(12_000) { compose.onAllNodesWithTag("network-pages").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText(context.getString(R.string.net_scene_active)).performClick()
        compose.onNodeWithTag("network-pages").performTouchInput { swipeLeft() }
        compose.onNodeWithTag("network-page-1").assertIsSelected()
        compose.onNodeWithTag("network-page-3").performClick()
        compose.onNodeWithTag("network-page-3").assertIsSelected()
        compose.onNodeWithTag("network-pages").performTouchInput { swipeRight() }
        compose.onNodeWithTag("network-page-2").assertIsSelected()
        compose.onNodeWithTag("network-page-0").performClick()
        compose.onNodeWithText(context.getString(R.string.net_scene_active)).assertIsOn()
        compose.onNodeWithTag("profile-save").assertIsEnabled()
    }
}
