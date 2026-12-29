package io.weave.client.ui

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.provider.Settings
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResult
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.core.app.ActivityOptionsCompat
import androidx.test.platform.app.InstrumentationRegistry
import io.weave.client.BuildConfig
import io.weave.client.R
import io.weave.client.domain.WeaveLanguage
import io.weave.client.ui.theme.WeaveTheme
import io.weave.client.ui.update.InstalledNextPackage
import io.weave.client.ui.update.NextRelease
import io.weave.client.ui.update.NextUpdateController
import io.weave.client.ui.update.fixtureNextRelease
import java.io.File
import java.io.IOException
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.awaitCancellation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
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
                    NextUpdateController(context, scope, { InstalledNextPackage(122, NextRelease.ARM64) }, preferenceStore = { prefs },
                        downloadApk = { _, _, _ -> downloads.incrementAndGet(); apk },
                        installApk = { _, _, _ -> sessions.incrementAndGet(); 43 },
                    ) { _, _, _ -> true to release }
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
        val owner = object : ActivityResultRegistryOwner {
            override val activityResultRegistry = object : ActivityResultRegistry() {
                override fun <I, O> onLaunch(requestCode: Int, contract: ActivityResultContract<I, O>,
                    input: I, options: ActivityOptionsCompat?) {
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
                    NextUpdateController(context, scope, { InstalledNextPackage(122, NextRelease.ARM64) }, preferenceStore = { prefs },
                        downloadApk = { _, _, _ -> apk },
                        saveApk = { _, _, _, _ -> error("Cancelled picker must not write an APK") },
                    ) { _, _, _ ->
                        when (checks.incrementAndGet()) {
                            1 -> true to release
                            2 -> try {
                                awaitCancellation()
                            } finally {
                                cancelledChecks.incrementAndGet()
                            }
                            else -> true to null
                        }
                    }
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
                    NextUpdateController(context, scope, { InstalledNextPackage(122, NextRelease.ARM64) }, preferenceStore = { prefs },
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
                    ) { _, _, _ -> true to fixtureNextRelease() }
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
            compose.onNodeWithTag("app-update-status").assertTextEquals("40%")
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
            compose.onAllNodesWithTag("app-update-close").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText("This version or device does not support updates from GitHub.").assertIsDisplayed()
        compose.onNodeWithTag("app-update-check").assertDoesNotExist()
        compose.onNodeWithTag("app-update-close").assertIsEnabled()
        compose.onNodeWithTag("app-update-download").assertDoesNotExist()
        compose.onNodeWithTag("app-update-automatic").assertDoesNotExist()
        compose.onNodeWithText("Close").performClick()
        compose.onNodeWithTag("app-update-dialog").assertDoesNotExist()
    }

    @Test fun feedAndVerificationFailuresHaveDistinctRecoveryAndNoUnsafeInstall() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val choice = PackagedAppLocale.availableChoices(context, active = null).single { it.tag == "ar-EG" }
        val arabic = checkNotNull(PackagedAppLocale.readChoice(context, choice))
        val resources = arabic.wrap(context).resources
        val name = "update_panel_${UUID.randomUUID()}"
        val prefs = context.getSharedPreferences(name, Context.MODE_PRIVATE)
        val checks = AtomicInteger()
        val release = fixtureNextRelease()
        fun waitForStatus(id: Int) {
            val expected = resources.getString(id)
            compose.waitUntil(8_000) { compose.onAllNodesWithText(expected).fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithTag("app-update-status").assertTextEquals(expected)
        }
        try {
            compose.setContent {
                val scope = rememberCoroutineScope()
                val controller = remember {
                    NextUpdateController(context, scope, { InstalledNextPackage(122, NextRelease.ARM64) }, preferenceStore = { prefs },
                        downloadApk = { _, _, _ -> throw IOException("Invalid fixture") },
                        installApk = { _, _, _ -> error("Unverified package") },
                    ) { _, _, _ ->
                        when (checks.incrementAndGet()) {
                            1 -> throw IOException("Offline fixture")
                            2 -> true to release
                            else -> true to null
                        }
                    }
                }
                val snackbar = remember { SnackbarHostState() }
                androidx.compose.runtime.LaunchedEffect(controller) { controller.foreground() }
                CompositionLocalProvider(
                    LocalWeaveLanguage provides WeaveLanguage.ENGLISH,
                    LocalReleasedAppCopy provides arabic.copy,
                    LocalResources provides resources,
                    LocalDensity provides Density(LocalDensity.current.density, 1.5f),
                    LocalLayoutDirection provides LayoutDirection.Rtl,
                ) {
                    WeaveTheme { NextUpdateUi(controller, true, false, snackbar, {}, {}) }
                }
            }
            waitForStatus(R.string.app_update_network)
            compose.onNodeWithTag("app-update-automatic").performScrollTo().assertIsOn().performClick().assertIsOff()
            compose.onNodeWithTag("app-update-check").performScrollTo().performClick()
            compose.waitUntil(8_000) { compose.onAllNodesWithTag("app-update-download").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithTag("app-update-status").assertTextEquals(release.version)
            compose.onNodeWithTag("app-update-check").assertContentDescriptionEquals("التحقق من التحديثات")
            compose.onNodeWithTag("app-update-download").assertTextEquals("تنزيل وتثبيت")
            compose.onNodeWithTag("app-update-detail").assertTextEquals(
                resources.getString(R.string.app_update_size, BuildConfig.VERSION_NAME, "1 B"))
            compose.onNodeWithTag("app-update-save").assertContentDescriptionEquals("حفظ حزمة التثبيت")
            compose.onNodeWithTag("app-update-download").performScrollTo().performClick()
            waitForStatus(R.string.app_update_verify_failed)
            compose.onNodeWithTag("app-update-save").assertIsEnabled()
            compose.onNodeWithTag("app-update-install").assertDoesNotExist()
            compose.onNodeWithTag("app-update-download").assertDoesNotExist()
            compose.onNodeWithTag("app-update-check").performScrollTo().performClick()
            waitForStatus(R.string.app_update_current)
            compose.onNodeWithTag("app-update-detail").assertTextEquals(
                resources.getString(R.string.app_update_build, BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE.toString()))
            compose.onNodeWithTag("app-update-save").assertDoesNotExist()
            assertEquals(3, checks.get())
        } finally {
            context.deleteSharedPreferences(name)
        }
    }
}
