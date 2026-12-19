package io.weave.client.ui

import android.content.Context
import android.content.Intent
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.util.Log
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import io.weave.client.MainActivity
import io.weave.client.data.ProfileStorage
import io.weave.client.data.QuickStartStore
import io.weave.client.domain.StartupCheck
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/** Test-only, in-process launch-to-Home observation. This is not an Android cold-start benchmark. */
class HomeReadinessProbeTest {
    @get:Rule val compose = createEmptyComposeRule()

    private enum class Phase { PENDING, PROFILE_LOADING, PROFILE_RECOVERY, HOME_LOADING, HOME_READY }

    private fun fixture(): Context {
        val runner = InstrumentationRegistry.getInstrumentation()
        val app = runner.targetContext
        check(app.packageName == "io.weave.client.next.acceptance") { "Use the separate acceptance application ID" }
        check(InstrumentationRegistry.getArguments().getString("weaveIsolatedEmulator") == "1")
        fun shell(line: String): String = ParcelFileDescriptor.AutoCloseInputStream(runner.uiAutomation.executeShellCommand(line))
            .bufferedReader().use { it.readText().trim() }
        check(shell("getprop ro.kernel.qemu") == "1")
        check(shell("settings get global airplane_mode_on") == "1")
        check(shell("ip route").lineSequence().none { it.startsWith("default ") })
        // Warm up a fresh fixture via the real welcome action, outside every timed observation.
        val guide = QuickStartStore(app)
        if (!guide.wasSeen()) launch(app).use {
            compose.waitUntil(25_000) {
                guide.wasSeen() || compose.onAllNodesWithTag("quick-start-skip").fetchSemanticsNodes().isNotEmpty()
            }
            if (!guide.wasSeen()) compose.onNodeWithTag("quick-start-skip").performClick()
            compose.waitUntil(5_000) { guide.wasSeen() }
        }
        return app
    }

    private fun launch(app: Context): ActivityScenario<MainActivity> =
        ActivityScenario.launch(Intent(app, MainActivity::class.java).setAction(Intent.ACTION_MAIN))

    private fun phase(scenario: ActivityScenario<MainActivity>): Phase {
        fun has(tag: String) = compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()
        if (has("profile-recovery")) return Phase.PROFILE_RECOVERY
        if (has("profile-loading")) return Phase.PROFILE_LOADING
        if (!has("navigation-tab-HOME") || !has("home-hero") || !has("home-exit-choice")) return Phase.PENDING
        var controlsReady = false
        scenario.onActivity { activity ->
            // The actual UI created this ViewModel. Do not instantiate one while loading.
            val model = ViewModelProvider(activity)[AppViewModel::class.java]
            val dashboard = model.dashboard.value
            controlsReady = model.hasLoadedLocalSubscriptions() &&
                dashboard.startupCheck == StartupCheck.COMPLETE && dashboard.coreAvailable
        }
        return if (controlsReady && compose.onAllNodes(isDialog()).fetchSemanticsNodes().isEmpty()) {
            Phase.HOME_READY
        } else Phase.HOME_LOADING
    }

    private fun awaitHome(scenario: ActivityScenario<MainActivity>): Long {
        var observed = 0L
        compose.waitUntil(25_000) {
            val phase = phase(scenario)
            check(phase != Phase.PROFILE_RECOVERY) { "Recovery is a failure, never a readiness sample" }
            (phase == Phase.HOME_READY).also { if (it) observed = SystemClock.elapsedRealtimeNanos() }
        }
        compose.onNodeWithTag("navigation-tab-HOME").assertIsDisplayed()
        compose.onNodeWithTag("home-exit-choice").assertIsDisplayed().assertHasClickAction()
        compose.onNodeWithTag("home-primary-action").assertIsDisplayed().assertIsEnabled().assertHasClickAction()
        assertEquals(Phase.HOME_READY, phase(scenario))
        return observed
    }

    @Test fun observeFirstUsableHomeOnlyAfterTheRealProfileAndSubscriptionsLoad() {
        val app = fixture()
        val started = SystemClock.elapsedRealtimeNanos()
        launch(app).use { scenario ->
            val observed = awaitHome(scenario)
            // Test-only observation, including dispatch and semantics polling.
            val elapsed = (observed - started) / 1_000_000
            Log.i("WeaveHomeReadyTest", "activity-scenario-to-observed-home-ms=$elapsed")
        }
    }

    @Test fun heldProfileLockShowsLoadingInsteadOfHome() = checkHeldProfile(recreate = false)

    @Test fun recreationDuringProfileReadKeepsControlsUnavailable() = checkHeldProfile(recreate = true)

    private fun checkHeldProfile(recreate: Boolean) {
        val app = fixture()
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val failure = AtomicReference<Throwable>()
        val holder = Thread({
            try {
                ProfileStorage.access(app) {
                    entered.countDown()
                    check(release.await(35, TimeUnit.SECONDS)) { "Timed out holding the acceptance fixture" }
                }
            } catch (error: Throwable) {
                failure.set(error)
                entered.countDown()
            }
        }, "acceptance-profile-lock").apply { isDaemon = true; start() }
        try {
            assertTrue("Profile latch", entered.await(5, TimeUnit.SECONDS))
            assertEquals(null, failure.get())
            launch(app).use { scenario ->
                fun assertLoading() {
                    compose.waitUntil(12_000) { phase(scenario) == Phase.PROFILE_LOADING }
                    compose.onNodeWithTag("profile-loading").assertIsDisplayed()
                    assertTrue(compose.onAllNodesWithTag("navigation-tab-HOME").fetchSemanticsNodes().isEmpty())
                    assertTrue(compose.onAllNodesWithTag("home-primary-action").fetchSemanticsNodes().isEmpty())
                }
                assertLoading()
                if (recreate) {
                    scenario.recreate()
                    assertLoading()
                }
                release.countDown()
                awaitHome(scenario)
            }
        } finally {
            release.countDown()
            holder.join(5_000)
            assertFalse(holder.isAlive)
            assertEquals(null, failure.get())
        }
    }
}
