package io.weave.client.ui

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Looper
import android.provider.Settings
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResult
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.core.app.ActivityOptionsCompat
import androidx.test.platform.app.InstrumentationRegistry
import io.weave.client.domain.WeaveLanguage
import io.weave.client.ui.update.fixtureNextRelease
import java.io.File
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import io.weave.client.ui.theme.WeaveTheme
import io.weave.client.ui.update.NextUpdateController
import kotlinx.coroutines.awaitCancellation
import org.junit.Rule
import org.junit.Test

/** Real debug build UI only. This package cannot use the official updater or touch the feed. */
class NextUpdateUiTest {
    @get:Rule val compose = createComposeRule()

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
                        downloadApk = { _, _, _ -> downloads.incrementAndGet(); apk },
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

    @Test fun cancellingTheSavePickerStillAllowsCheckingForUpdates() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val prefsName = "save_cancel_update_${UUID.randomUUID()}"
        val prefs = context.getSharedPreferences(prefsName, Context.MODE_PRIVATE)
        val apk = File.createTempFile("fixture-save-cancel-", ".apk", context.cacheDir)
        val release = fixtureNextRelease()
        val checks = AtomicInteger()
        val cancelledChecks = AtomicInteger()
        val launches = AtomicInteger()
        val appliedStatuses = ConcurrentHashMap.newKeySet<String>()
        val owner = object : ActivityResultRegistryOwner {
            override val activityResultRegistry = object : ActivityResultRegistry() {
                override fun <I, O> onLaunch(requestCode: Int, contract: ActivityResultContract<I, O>,
                    input: I, options: ActivityOptionsCompat?) {
                    assertEquals(Looper.getMainLooper(), Looper.myLooper())
                    assertEquals(Intent.ACTION_CREATE_DOCUMENT, contract.createIntent(context, input).action)
                    launches.incrementAndGet()
                    dispatchResult(requestCode, Activity.RESULT_CANCELED, null)
                }
            }
        }
        try {
            compose.setContent {
                val scope = rememberCoroutineScope()
                val controller = remember {
                    NextUpdateController(context, scope, { 122 }, preferenceStore = { prefs },
                        downloadApk = { _, _, _ -> apk },
                        saveApk = { _, _, _, _ -> error("Cancelled picker must not write an APK") },
                    ) { _, _ ->
                        assertTrue("Fixture feed must exercise the worker dispatch", Looper.myLooper() != Looper.getMainLooper())
                        when (checks.incrementAndGet()) {
                            1 -> true to release
                            2 -> try {
                                awaitCancellation()
                            } finally {
                                assertTrue("Cancellation must return through the worker", Looper.myLooper() != Looper.getMainLooper())
                                cancelledChecks.incrementAndGet()
                            }
                            else -> true to null
                        }
                    }
                }
                // Observe the real controller transitions without adding any Compose state.
                val statusAtApply = controller.status
                SideEffect {
                    check(Looper.myLooper() == Looper.getMainLooper()) {
                        "Updater composition must apply on Android main: $statusAtApply"
                    }
                    statusAtApply?.let(appliedStatuses::add)
                }
                val snackbar = remember { SnackbarHostState() }
                androidx.compose.runtime.LaunchedEffect(controller) { controller.foreground() }
                CompositionLocalProvider(LocalActivityResultRegistryOwner provides owner,
                    LocalWeaveLanguage provides WeaveLanguage.ENGLISH) {
                    WeaveTheme { NextUpdateUi(controller, true, false, snackbar, {}, {}) }
                }
            }
            compose.waitUntil(8_000) {
                compose.onAllNodesWithTag("app-update-save").fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNodeWithTag("app-update-save").performClick()
            compose.waitUntil(8_000) { launches.get() == 1 }
            compose.onNodeWithTag("app-update-check").assertIsEnabled().performClick()
            compose.waitUntil(8_000) { checks.get() == 2 }
            compose.onNodeWithTag("app-update-cancel").assertIsEnabled().performClick()
            compose.waitUntil(8_000) {
                cancelledChecks.get() == 1 &&
                    compose.onAllNodesWithTag("app-update-install").fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNodeWithTag("app-update-install").assertIsDisplayed()
            assertTrue(apk.isFile)
            compose.onNodeWithTag("app-update-check").assertIsEnabled().performClick()
            compose.waitUntil(8_000) {
                checks.get() == 3 &&
                    compose.onAllNodesWithTag("app-update-progress").fetchSemanticsNodes().isEmpty()
            }
            compose.onNodeWithTag("app-update-install").assertDoesNotExist()
            compose.onNodeWithTag("app-update-save").assertDoesNotExist()
            compose.waitForIdle()
            assertTrue(appliedStatuses.containsAll(listOf("CHECKING", "VERIFIED", "CURRENT")))
        } finally {
            apk.delete()
            context.deleteSharedPreferences(prefsName)
        }
    }

    @Test fun cancellingDownloadPreventsHandoffAndAllowsRetry() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val prefsName = "download_cancel_update_${UUID.randomUUID()}"
        val prefs = context.getSharedPreferences(prefsName, Context.MODE_PRIVATE)
        val apk = File.createTempFile("fixture-download-retry-", ".apk", context.cacheDir)
        val downloads = AtomicInteger()
        val cancelledDownloads = AtomicInteger()
        val handoffs = AtomicInteger()
        val owner = object : ActivityResultRegistryOwner {
            override val activityResultRegistry = object : ActivityResultRegistry() {
                override fun <I, O> onLaunch(requestCode: Int, contract: ActivityResultContract<I, O>,
                    input: I, options: ActivityOptionsCompat?) {
                    assertEquals(Intent.ACTION_CREATE_DOCUMENT, contract.createIntent(context, input).action)
                    handoffs.incrementAndGet()
                    dispatchResult(requestCode, Activity.RESULT_CANCELED, null)
                }
            }
        }
        try {
            compose.setContent {
                val scope = rememberCoroutineScope()
                val controller = remember {
                    NextUpdateController(context, scope, { 122 }, preferenceStore = { prefs },
                        downloadApk = { _, _, reportProgress ->
                            if (downloads.incrementAndGet() == 1) {
                                reportProgress(40)
                                try {
                                    awaitCancellation()
                                } finally {
                                    cancelledDownloads.incrementAndGet()
                                }
                            }
                            apk
                        },
                        installApk = { _, _, _ -> error("Cancelled download must not install an APK") },
                        saveApk = { _, _, _, _ -> error("Cancelled picker must not save an APK") },
                    ) { _, _ -> true to fixtureNextRelease() }
                }
                val snackbar = remember { SnackbarHostState() }
                androidx.compose.runtime.LaunchedEffect(controller) { controller.foreground() }
                CompositionLocalProvider(LocalActivityResultRegistryOwner provides owner,
                    LocalWeaveLanguage provides WeaveLanguage.ENGLISH) {
                    WeaveTheme { NextUpdateUi(controller, true, false, snackbar, {}, {}) }
                }
            }
            compose.waitUntil(8_000) {
                compose.onAllNodesWithTag("app-update-download").fetchSemanticsNodes(atLeastOneRootRequired = false).isNotEmpty()
            }
            compose.onNodeWithTag("app-update-download").performClick()
            compose.waitUntil(8_000) { downloads.get() == 1 }
            compose.onNodeWithTag("app-update-progress").assert(SemanticsMatcher.expectValue(
                SemanticsProperties.ProgressBarRangeInfo, ProgressBarRangeInfo(0.4f, 0f..1f),
            ))
            compose.onNodeWithText("Cancel").assertIsEnabled().performClick()
            compose.waitUntil(8_000) {
                cancelledDownloads.get() == 1 &&
                    compose.onAllNodesWithTag("app-update-download").fetchSemanticsNodes(atLeastOneRootRequired = false).isNotEmpty()
            }
            assertEquals(0, handoffs.get())
            compose.onNodeWithTag("app-update-progress").assertDoesNotExist()
            compose.onNodeWithTag("app-update-install").assertDoesNotExist()
            compose.onNodeWithTag("app-update-save").assertIsEnabled().performClick()
            compose.waitUntil(8_000) { handoffs.get() == 1 }
            assertEquals(2, downloads.get())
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
