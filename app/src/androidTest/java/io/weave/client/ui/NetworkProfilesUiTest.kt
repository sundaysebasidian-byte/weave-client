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
