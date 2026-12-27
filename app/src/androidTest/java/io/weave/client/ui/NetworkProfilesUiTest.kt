package io.weave.client.ui

import android.content.res.Configuration
import android.graphics.Bitmap
import androidx.compose.ui.platform.LocalResources
import io.weave.client.domain.WeaveLanguage
import java.util.Locale
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Surface
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import io.weave.client.R
import io.weave.client.apps.InstalledApp
import io.weave.client.data.NetworkProfileStore
import io.weave.client.domain.NetworkPreferences
import io.weave.client.domain.WeavePalette
import io.weave.client.routing.NetworkProfiles
import io.weave.client.routing.LinkClass
import io.weave.client.ui.theme.WeaveTheme
import java.io.File
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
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
                SideEffect {
                    check(android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) {
                        "App picker composition must publish on the Android main thread"
                    }
                }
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
        compose.waitForIdle() // Complete pending composition before the rule disposes the activity.
    }

    @Test fun appPickerShowsLimitAndNeverSilentlyTruncatesMatches() {
        val matching = List(128) { InstalledApp("fixture.$it", "Maps Pro $it", "M", 0, category = 0) }
        val apps = matching + InstalledApp("fixture.lite", "Maps Lite", "L", 0, category = 0) +
            InstalledApp("fixture.photo", "Photos", "P", 0, category = 3)
        var batch = emptyList<InstalledApp>()
        var single = ""
        compose.setContent {
            WeaveTheme(palette = WeavePalette.MINIMAL_LIGHT) {
                AppPickerDialog(apps, {}, { single = it }, onBatch = { batch = it })
            }
        }
        compose.onNodeWithTag("app-batch-limit").assertDoesNotExist()
        compose.onNodeWithTag("app-category-0").performClick()
        compose.onNodeWithTag("app-batch").assertDoesNotExist()
        compose.onNodeWithTag("app-batch-limit").assertIsDisplayed()
        compose.onNodeWithText("Maps Pro 0").performClick()
        compose.runOnIdle { org.junit.Assert.assertEquals("fixture.0", single) }
        compose.onNode(hasSetTextAction()).performTextReplacement("Maps Pro")
        compose.onNodeWithTag("app-batch-limit").assertDoesNotExist()
        compose.onNodeWithTag("app-batch").performClick()
        compose.runOnIdle { org.junit.Assert.assertEquals(matching, batch) }
        compose.onNode(hasSetTextAction()).performTextReplacement("Maps")
        compose.onNodeWithTag("app-batch-limit").assertIsDisplayed()
        compose.onNodeWithTag("app-batch").assertDoesNotExist()
    }

    @Test fun appPickerReviewsExplicitChoicesAcrossFiltersAndDropsRemovedApps() {
        val game = InstalledApp("fixture.game", "Arcade", "A", 0, category = 0)
        val photo = InstalledApp("fixture.photo", "Camera", "C", 0, category = 3)
        val other = InstalledApp("fixture.other", "Unrelated", "U", 0, category = 3)
        var apps by mutableStateOf(listOf(game, photo, other))
        var batch = emptyList<InstalledApp>()
        var open by mutableStateOf(true)
        var status by mutableStateOf(InstalledAppsStatus.READY)
        compose.setContent {
            WeaveTheme(palette = WeavePalette.MINIMAL_LIGHT) {
                val state = rememberSaveableStateHolder()
                if (open) state.SaveableStateProvider("route-app-picker") {
                    AppPickerDialog(
                        apps, {}, { error("Unexpected single tap") },
                        onBatch = { batch = it; open = false },
                        status = status,
                    )
                }
            }
        }
        compose.onNodeWithTag("app-multi").performClick()
        compose.onNodeWithTag("app-category-0").performClick()
        compose.onNodeWithText(game.label).performClick().assertIsOn()
        compose.onNodeWithTag("app-category-3").performClick()
        compose.onNode(hasSetTextAction()).performTextReplacement("Cam")
        compose.onNodeWithText(photo.label).performClick().assertIsOn()
        compose.onNodeWithTag("app-review").performClick()
        compose.onNodeWithText(game.label).assertIsOn()
        compose.onNodeWithText(photo.label).assertIsOn()
        compose.onNodeWithText(other.label).assertDoesNotExist()
        compose.onNodeWithTag("app-batch").performClick()
        compose.onNodeWithTag("app-review").assertDoesNotExist()
        compose.runOnIdle {
            org.junit.Assert.assertEquals(listOf(game, photo), batch)
            open = true
            status = InstalledAppsStatus.LOADING
            apps = emptyList()
        }
        compose.onNodeWithTag("app-batch").assertDoesNotExist()
        compose.runOnIdle {
            apps = listOf(game, photo, other)
            status = InstalledAppsStatus.READY
        }
        compose.onNodeWithTag("app-review").assertIsSelected()
        compose.onNodeWithText(game.label).assertIsOn()
        compose.onNodeWithText(photo.label).assertIsOn()
        compose.runOnIdle { apps = listOf(photo, other) }
        compose.onNodeWithText(game.label).assertDoesNotExist()
        compose.runOnIdle { apps = listOf(game, photo, other) }
        compose.onNodeWithText(game.label).assertDoesNotExist()
        compose.onNodeWithTag("app-review").performClick()
        compose.onNodeWithTag("app-category-3").assertIsSelected()
        compose.onNode(hasSetTextAction()).assertTextContains("Cam")
        compose.onNodeWithText(photo.label).performClick().assertIsOff()
        compose.onNodeWithTag("app-batch").assertDoesNotExist()
        compose.onNodeWithTag("app-multi").performClick()
        compose.onNodeWithTag("app-review").assertDoesNotExist()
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

    @Test fun savingEarlierSettingsKeepsNewerDraftAndRequiresAnotherTap() = withProfileCommits { backend ->
        var closed = 0
        compose.setContent { WeaveTheme {
            NetworkProfilesEditor(NetworkPreferences(), backend::load, backend::save) { closed++ }
        } }
        awaitProfiles()
        val scene = compose.onNodeWithText(context.getString(R.string.net_scene_active))
        val save = compose.onNodeWithTag("profile-save")
        scene.performClick()
        val tap = requireNotNull(save.fetchSemanticsNode().config[SemanticsActions.OnClick].action)
        compose.runOnIdle { tap(); tap() } // Two original callbacks before recomposition.
        save.assertIsNotEnabled()
        compose.runOnIdle { assertEquals(1, backend.requests.size) }

        compose.onNodeWithText(context.getString(R.string.net_cell)).performClick()
        scene.assertIsOff().performClick().assertIsOn()
        compose.onNodeWithTag("network-page-3").performClick().assertIsSelected()
        val field = compose.onNode(hasSetTextAction() and hasText(context.getString(R.string.net_url)))
        val validAddress = "https://example.org/probe"
        val invalidAddress = validAddress.padEnd(257, 'x')
        field.performTextReplacement(invalidAddress)
        compose.runOnIdle { backend.requests.single().succeed("revision-one", needsReconnect = true) }
        compose.onNodeWithTag("profile-save-earlier-receipt").assertExists()
        compose.onNodeWithText(context.getString(R.string.net_reconnect)).assertExists()
        field.assertTextContains(invalidAddress)
        save.assertIsNotEnabled()
        field.performTextReplacement(validAddress)
        save.assertIsEnabled()
        compose.runOnIdle {
            assertEquals(listOf(setOf(LinkClass.WIFI)), backend.requests.map { it.next.scenes.keys })
            assertEquals(0, closed)
        }

        save.performClick()
        compose.onNodeWithTag("profile-save-earlier-receipt").assertDoesNotExist()
        compose.onNodeWithText(context.getString(R.string.net_reconnect)).assertExists()
        compose.runOnIdle {
            assertEquals(2, backend.requests.size)
            val later = backend.requests.last()
            assertEquals(setOf(LinkClass.WIFI, LinkClass.CELLULAR), later.next.scenes.keys)
            assertEquals(validAddress, later.next.healthUrl)
            assertEquals("revision-one", later.expected.revision)
            later.succeed("revision-two")
        }
        compose.runOnIdle { assertEquals(1, closed) }
    }

    @Test fun failedOrRetiredProfileSaveCannotCloseNewEditor() = withProfileCommits { backend ->
        val editor = mutableIntStateOf(0)
        val closed = mutableListOf<Int>()
        compose.setContent { WeaveTheme {
            val owner = editor.intValue
            key(owner) {
                NetworkProfilesEditor(NetworkPreferences(), backend::load, backend::save) { closed += owner }
            }
        } }
        awaitProfiles()
        val scene = compose.onNodeWithText(context.getString(R.string.net_scene_active))
        val save = compose.onNodeWithTag("profile-save")
        scene.performClick()
        save.performClick()
        compose.runOnIdle { backend.requests.single().response.completeExceptionally(IOException("fixture")) }
        compose.onNodeWithText(context.getString(R.string.net_error)).assertExists()
        compose.onNodeWithTag("profile-save-earlier-receipt").assertDoesNotExist()
        scene.assertIsOn()
        save.assertIsEnabled()
        compose.runOnIdle { assertTrue(closed.isEmpty()) }

        save.performClick()
        compose.runOnIdle { editor.intValue = 1 } // A recreated editor, before the accepted callback returns.
        awaitProfiles()
        scene.assertIsOff()
        save.assertIsNotEnabled()
        compose.runOnIdle { backend.requests.last().succeed("retired-revision") }
        compose.waitUntil(5000) { backend.completed.get() == 1 }
        compose.runOnIdle {
            assertEquals(2, backend.requests.size)
            assertTrue(closed.isEmpty())
        }
        scene.assertIsOff()
        save.assertIsNotEnabled()
        compose.onNodeWithTag("profile-save-earlier-receipt").assertDoesNotExist()
    }

    @Test fun reloadFailureKeepsLaterEditsSaveableAgainstPersistedRevision() = withProfileCommits { backend ->
        var closed = 0
        compose.setContent { WeaveTheme {
            NetworkProfilesEditor(NetworkPreferences(), backend::load, backend::save) { closed++ }
        } }
        awaitProfiles()
        val scene = compose.onNodeWithText(context.getString(R.string.net_scene_active))
        val save = compose.onNodeWithTag("profile-save")
        val reconnect = compose.onNodeWithText(context.getString(R.string.net_reconnect))
        val writeError = compose.onNodeWithText(context.getString(R.string.net_error))
        scene.performClick()
        val tap = requireNotNull(save.fetchSemanticsNode().config[SemanticsActions.OnClick].action)
        save.performClick()
        compose.runOnIdle { backend.requests.single().succeed("revision-one", needsReconnect = true) }

        // Exactly the last draft was persisted. Reconnect is not a second storage write.
        reconnect.assertExists()
        compose.onNodeWithTag("profile-save-earlier-receipt").assertDoesNotExist()
        save.assertIsNotEnabled()
        compose.runOnIdle {
            tap()
            assertEquals(1, backend.requests.size)
            assertEquals(0, closed)
        }

        compose.onNodeWithText(context.getString(R.string.net_cell)).performClick()
        scene.assertIsOff().performClick().assertIsOn()
        reconnect.assertExists()
        save.assertIsEnabled().performClick() // r2 incorrectly left Save disabled here.
        compose.runOnIdle {
            val later = backend.requests[1]
            assertEquals("revision-one", later.expected.revision)
            assertEquals(setOf(LinkClass.WIFI, LinkClass.CELLULAR), later.next.scenes.keys)
            later.response.completeExceptionally(IOException("fixture"))
        }
        reconnect.assertExists()
        writeError.assertExists()
        scene.assertIsOn()
        save.assertIsEnabled().performClick()
        writeError.assertDoesNotExist()
        reconnect.assertExists()
        compose.runOnIdle {
            assertEquals(3, backend.requests.size)
            val retry = backend.requests.last()
            assertEquals("revision-one", retry.expected.revision)
            assertEquals(backend.requests[1].next, retry.next)
            retry.succeed("revision-two")
        }
        reconnect.assertDoesNotExist()
        compose.runOnIdle { assertEquals(1, closed) }
    }

    private fun withProfileCommits(block: (DeferredProfileCommits) -> Unit) {
        val backend = DeferredProfileCommits()
        try {
            block(backend)
        } finally {
            backend.releasePending()
        }
    }

    private fun awaitProfiles() {
        compose.waitUntil(5000) {
            compose.onAllNodesWithTag("network-pages").fetchSemanticsNodes().isNotEmpty()
        }
    }

    private class DeferredProfileCommits {
        private val original = NetworkProfileStore.Snapshot(NetworkProfiles(), "fixture-epoch", "start")
        private val choices = NetworkChoices(emptyList(), emptyList(), emptySet(), false)
        val requests = CopyOnWriteArrayList<Request>()
        val completed = java.util.concurrent.atomic.AtomicInteger()

        suspend fun load() = original to choices

        suspend fun save(
            expected: NetworkProfileStore.Snapshot, next: NetworkProfiles, options: NetworkChoices,
        ): NetworkProfileSaveReceipt {
            assertEquals(choices, options)
            val request = Request(expected, next)
            requests += request
            return withContext(NonCancellable) {
                withTimeout(10_000L) { request.response.await().also { completed.incrementAndGet() } }
            }
        }

        fun releasePending() {
            requests.forEach { it.response.cancel() }
        }

        data class Request(val expected: NetworkProfileStore.Snapshot, val next: NetworkProfiles) {
            val response = CompletableDeferred<NetworkProfileSaveReceipt>()
            fun succeed(revision: String, needsReconnect: Boolean = false) = response.complete(
                NetworkProfileSaveReceipt(NetworkProfileStore.Snapshot(next, expected.epoch, revision), needsReconnect),
            )
        }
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
