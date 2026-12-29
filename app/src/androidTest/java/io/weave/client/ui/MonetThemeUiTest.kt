package io.weave.client.ui

import android.app.Activity
import android.graphics.BitmapFactory
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.requiredWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import androidx.test.platform.app.InstrumentationRegistry
import io.weave.client.domain.WeavePalette
import io.weave.client.ui.theme.MonetArt
import io.weave.client.ui.theme.WeaveTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class MonetThemeUiTest {
    @get:Rule val compose = createComposeRule()

    @Test fun paintingIsSharedAcrossPagesAndLeavingRestoresStatusIcons() {
        val palette = mutableStateOf(WeavePalette.IMPRESSION_SUNRISE)
        val home = mutableStateOf(true)
        val dark = mutableStateOf(false)
        val state = HomeFixtures.byName("connected-unverified").state
        lateinit var activity: Activity
        var current: MonetPainting? = null
        val header = MonetListHeader(includesStatusBar = false)
        var taps = 0
        compose.setContent {
            activity = requireNotNull(LocalActivity.current)
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 1.5f)) {
                WeaveTheme(palette.value, darkTheme = dark.value) {
                    val painting = LocalMonetPainting.current
                    SideEffect { current = painting }
                    val height = remember { mutableIntStateOf(0) }
                    Box(Modifier.requiredWidth(320.dp).fillMaxSize()) {
                        MonetAtmosphere(
                            Modifier.fillMaxSize(), home = home.value, homeTitleHeight = { height.intValue },
                            listHeader = if (home.value) null else header,
                        )
                        if (home.value) {
                            HomeScreen({}, state, onConnect = { taps++ }, onModeSelected = {},
                                onDefaultRouteClick = {}, onMoreClick = {}, onIpQuality = {},
                                onCheckLink = { error("Rendering must not probe") },
                                contentPadding = PaddingValues(0.dp), onTitleHeight = { height.intValue = it })
                        } else {
                            val list = rememberLazyListState()
                            CompositionLocalProvider(LocalMonetListHeader provides header) {
                                BindMonetHeader(list)
                                LazyColumn(Modifier.fillMaxSize().testTag("painted-list"), state = list) {
                                    item { LibraryHeader("订阅") {} }
                                    items(60) { Box(Modifier.height(64.dp)) }
                                }
                            }
                        }
                    }
                }
            }
        }

        fun bars(expectDark: Boolean) = compose.runOnIdle {
            val window = activity.window
            assertEquals(expectDark, WindowCompat.getInsetsController(window, window.decorView).isAppearanceLightStatusBars)
        }
        fun awaitHome(art: MonetArt) {
            compose.waitUntil(8_000) { compose.onAllNodesWithTag("monet-home").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithTag("monet-home").assertIsDisplayed()
            compose.runOnIdle { assertEquals(art, current?.art) }
        }
        awaitHome(MonetArt.SUNRISE)
        bars(false)
        compose.onNodeWithTag("home-primary-action").assertIsDisplayed().assertIsEnabled().performClick()
        val first = compose.runOnIdle {
            assertEquals(1, taps)
            home.value = false
            requireNotNull(current).image
        }
        compose.onNodeWithTag("monet-header").assertIsDisplayed()
        bars(false)
        val cached = compose.runOnIdle {
            assertTrue(header.expandedHeight(0) > 0)
            requireNotNull(current).lighting
        }
        compose.onNodeWithTag("painted-list").performScrollToIndex(30)
        compose.runOnIdle {
            assertEquals(0, header.expandedHeight(0))
            assertSame(cached, current?.lighting)
            assertSame(first, current?.image)
        }
        compose.onNodeWithTag("painted-list").performScrollToIndex(0)
        compose.runOnIdle {
            assertTrue(header.expandedHeight(0) > 0)
            assertSame(first, current?.image)
            home.value = true
            palette.value = WeavePalette.POPPY_FIELD
        }
        awaitHome(MonetArt.POPPY)
        bars(true)
        compose.runOnIdle { dark.value = true }
        bars(false)
        compose.runOnIdle { palette.value = WeavePalette.MINIMAL_LIGHT }
        compose.onNodeWithTag("monet-home").assertDoesNotExist()
        compose.onNodeWithTag("monet-header").assertDoesNotExist()
        compose.runOnIdle { assertNull(current) }
        bars(true)
        compose.onNodeWithTag("home-primary-action").assertIsDisplayed().assertIsEnabled()
    }

    @Test fun packagedPaintingsKeepTheirGlazeWithinSixtyPercent() {
        val resources = InstrumentationRegistry.getInstrumentation().targetContext.resources
        for (art in MonetArt.entries) {
            val bitmap = requireNotNull(BitmapFactory.decodeResource(resources, art.resource))
            try {
                for (dark in listOf(false, true)) {
                    val levels = MonetLighting.sample(art, dark, bitmap.width, bitmap.height, bitmap.width) { y, row ->
                        bitmap.getPixels(row, 0, bitmap.width, 0, y, bitmap.width, 1)
                    }
                    for (height in listOf(64, 88, 110, 145, 240, 360)) {
                        val depth = height / 780f
                        val title = levels.alpha(depth, smallText = false, fullScreen = false)
                        val body = levels.alpha(depth, smallText = true, fullScreen = false)
                        val home = levels.alpha(depth, smallText = true, fullScreen = true)
                        // Include the half-strength black layer in the 60% limit at night.
                        val limit = if (dark) 50 else 153
                        assertTrue("$art dark=$dark h=$height", title in 0..body && body <= limit && home <= limit)
                    }
                }
            } finally {
                bitmap.recycle()
            }
        }
    }
}
