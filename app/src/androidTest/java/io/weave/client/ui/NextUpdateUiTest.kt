package io.weave.client.ui

import android.app.Activity
import android.content.Context
import android.graphics.Bitmap
import android.provider.Settings
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResult
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.core.app.ActivityOptionsCompat
import androidx.test.platform.app.InstrumentationRegistry
import io.weave.client.domain.WeaveLanguage
import io.weave.client.ui.update.fixtureNextRelease
import java.io.File
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import io.weave.client.ui.theme.WeaveTheme
import io.weave.client.ui.update.NextUpdateController
import org.junit.Rule
import org.junit.Test

/** Real debug build UI only. This package cannot use the official updater or touch the feed. */
class NextUpdateUiTest {
    @get:Rule val compose = createComposeRule()

    @Test fun viewUpdateNoticeOpensWithAvailableVersionAndInstallActionFirst() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val prefsName = "update_notice_${UUID.randomUUID()}"
        val prefs = context.getSharedPreferences(prefsName, Context.MODE_PRIVATE)
        val release = fixtureNextRelease()
        val downloads = AtomicInteger()
        try {
            compose.setContent {
                val scope = rememberCoroutineScope()
                val controller = remember {
                    NextUpdateController(context, scope, { 122 }, preferenceStore = { prefs },
                        downloadApk = { _, _ -> downloads.incrementAndGet(); error("Viewing an update must not download it") },
                    ) { _, _ -> true to release }
                }
                val snackbar = remember { SnackbarHostState() }
                var visible by remember { mutableStateOf(false) }
                LaunchedEffect(controller) { controller.foreground() }
                CompositionLocalProvider(LocalWeaveLanguage provides WeaveLanguage.ENGLISH) {
                    WeaveTheme {
                        SnackbarHost(snackbar)
                        NextUpdateUi(controller, visible, !visible, snackbar, { visible = true }, { visible = false })
                    }
                }
            }
            compose.onNodeWithTag("app-update-dialog").assertDoesNotExist()
            compose.waitUntil(8_000) {
                compose.onAllNodesWithText("View update").fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNodeWithText("View update").performClick()
            val available = compose.onNodeWithText("Available version").assertIsDisplayed()
            compose.onNodeWithText("${release.version} · Build ${release.build}").assertIsDisplayed()
            val install = compose.onNodeWithTag("app-update-download").assertIsDisplayed()
            val automatic = compose.onNodeWithTag("app-update-automatic")
            assertTrue(available.getUnclippedBoundsInRoot().top < install.getUnclippedBoundsInRoot().top)
            assertTrue(install.getUnclippedBoundsInRoot().bottom <= automatic.getUnclippedBoundsInRoot().top)
            assertEquals(0, downloads.get())

            if (InstrumentationRegistry.getArguments().getString("captureUi") == "true") {
                File(context.cacheDir, "weave-update-notice.png").outputStream().use {
                    assertTrue(compose.onNodeWithTag("app-update-dialog").captureToImage()
                        .asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, 100, it))
                }
            }
            compose.onNodeWithText("Close").performClick()
            compose.onNodeWithTag("app-update-dialog").assertDoesNotExist()
            compose.onNodeWithText("View update").assertDoesNotExist()
        } finally {
            context.deleteSharedPreferences(prefsName)
        }
    }

    @Test fun oneTapDownloadsAndHandsOffWithoutASecondInstallTap() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val prefsName = "one_tap_update_${UUID.randomUUID()}"
        val prefs = context.getSharedPreferences(prefsName, Context.MODE_PRIVATE)
        val apk = File.createTempFile("fixture-one-tap-", ".apk", context.cacheDir)
        val release = fixtureNextRelease()
        val downloads = AtomicInteger()
        val sessions = AtomicInteger()
        val permissions = AtomicInteger()
        val owner = object : ActivityResultRegistryOwner {
            override val activityResultRegistry = object : ActivityResultRegistry() {
                override fun <I, O> onLaunch(requestCode: Int, contract: ActivityResultContract<I, O>,
                    input: I, options: ActivityOptionsCompat?) {
                    assertEquals(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, contract.createIntent(context, input).action)
                    permissions.incrementAndGet()
                    dispatchResult(requestCode, ActivityResult(Activity.RESULT_CANCELED, null))
                }
            }
        }
        try {
            compose.setContent {
                val scope = rememberCoroutineScope()
                val controller = remember {
                    NextUpdateController(context, scope, { 122 }, preferenceStore = { prefs },
                        downloadApk = { _, _ -> downloads.incrementAndGet(); apk },
                        installApk = { _, _, _ -> sessions.incrementAndGet(); 43 },
                    ) { _, _ -> true to release }
                }
                val snackbar = remember { SnackbarHostState() }
                androidx.compose.runtime.LaunchedEffect(controller) { controller.foreground() }
                CompositionLocalProvider(LocalActivityResultRegistryOwner provides owner,
                    LocalWeaveLanguage provides WeaveLanguage.ENGLISH) {
                    WeaveTheme { NextUpdateUi(controller, true, false, snackbar, {}, {}) }
                }
            }
            compose.waitUntil(8_000) {
                compose.onAllNodesWithTag("app-update-download").fetchSemanticsNodes().isNotEmpty()
            }
            assertEquals(0, permissions.get() + sessions.get())
            compose.onNodeWithText("Download and install").performClick()
            compose.waitUntil(8_000) { sessions.get() + permissions.get() > 0 }
            compose.waitForIdle()
            assertEquals(1, downloads.get())
            assertEquals(1, sessions.get() + permissions.get())
            assertEquals(if (context.packageManager.canRequestPackageInstalls()) 1 else 0, sessions.get())
        } finally {
            apk.delete()
            context.deleteSharedPreferences(prefsName)
        }
    }

    @Test fun debugBuildShowsLocalizedExplanationAndNoDownloadAction() {
        var visible by mutableStateOf(true)
        compose.setContent {
            val context = LocalContext.current.applicationContext
            val scope = rememberCoroutineScope()
            val controller = remember { NextUpdateController(context, scope) }
            val snackbar = remember { SnackbarHostState() }
            androidx.compose.runtime.LaunchedEffect(controller) { controller.foreground() }
            CompositionLocalProvider(LocalWeaveLanguage provides WeaveLanguage.ENGLISH) {
                WeaveTheme {
                    NextUpdateUi(controller, visible, false, snackbar, {}, { visible = false })
                }
            }
        }
        compose.waitUntil(5_000) {
            compose.onAllNodesWithTag("app-update-status").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText("This version or device does not support updates from GitHub.").assertIsDisplayed()
        compose.onNodeWithTag("app-update-check").assertIsNotEnabled()
        compose.onNodeWithTag("app-update-download").assertDoesNotExist()
        compose.onNodeWithTag("app-update-automatic").assertDoesNotExist()
        compose.onNodeWithText("Close").performClick()
        compose.onNodeWithTag("app-update-dialog").assertDoesNotExist()
    }
}
