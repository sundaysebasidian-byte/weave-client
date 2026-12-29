package io.weave.client.ui.update

import android.content.Context
import android.content.pm.PackageInstaller
import android.net.Uri
import androidx.test.platform.app.InstrumentationRegistry
import io.weave.client.BuildConfig
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

internal fun fixtureNextRelease(): NextRelease {
    val tag = "weave-next-v0.4.1"
    val name = "Weave-Next-0.4.1-build123-arm64-v8a.apk"
    return requireNotNull(NextRelease.parse(tag, false, false, "0.4.0", name,
        "sha256:" + "0".repeat(64), 1L, "https://github.com/${NextRelease.REPO}/releases/download/$tag/$name"))
}

/** Isolated fixture: no outbound network, credentials or device data from another app. */
class NextUpdateOptOutTest {
    private suspend fun phase(name: String, block: suspend () -> Unit) {
        check(withTimeoutOrNull(8_000) { block(); true } == true) { "Update phase timed out: $name" }
    }

    @Test fun optingOutCancelsAnActiveCheckAndStillPermitsManualChecks() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "next_update_test_${UUID.randomUUID()}"
        val prefs = context.getSharedPreferences(name, Context.MODE_PRIVATE)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        try {
            assertTrue("Test process must be able to commit its isolated preferences",
                prefs.edit().putBoolean("automatic", true).putLong("attempt", 0L).commit())
            assertTrue(prefs.getBoolean("automatic", false))
            assertEquals(0L, prefs.getLong("attempt", -1L))
            val started = CompletableDeferred<Unit>()
            val cancelled = CompletableDeferred<Unit>()
            val first = NextUpdateController(context, scope, { InstalledNextPackage(112, NextRelease.ARM64) }, preferenceStore = { prefs }) { _, _, _ ->
                started.complete(Unit)
                try { awaitCancellation() } finally { cancelled.complete(Unit) }
            }
            phase("foreground reaches fake feed") {
                withContext(Dispatchers.Main) { first.foreground() }
                started.await()
            }
            assertTrue("Automatic attempt must be reserved before calling the feed", prefs.getLong("attempt", 0L) > 0L)
            phase("automatic fetch cancellation") {
                withContext(Dispatchers.Main) { first.changeAutomatic(false) }
                cancelled.await()
            }
            phase("first controller settles") {
                withContext(Dispatchers.Main) {
                    while (first.busy) delay(10)
                    assertNull(first.notice)
                    assertFalse(first.enabled)
                    assertFalse(prefs.getBoolean("automatic", true))
                    first.close()
                }
            }
            // A fresh controller must see the saved opt-out. Remove the cooldown so it cannot mask a bug.
            assertTrue(prefs.edit().remove("attempt").commit())
            val calls = AtomicInteger()
            val second = NextUpdateController(context, scope, { InstalledNextPackage(112, NextRelease.ARM64) }, preferenceStore = { prefs }) { _, _, _ ->
                calls.incrementAndGet()
                true to null
            }
            phase("reopened controller skips automatic fetch") {
                withContext(Dispatchers.Main) {
                    second.foreground()
                    while (second.busy) delay(10)
                    assertTrue(second.ready)
                    assertFalse(second.enabled)
                    assertEquals(0, calls.get())
                }
            }
            phase("manual fetch still works") {
                withContext(Dispatchers.Main) {
                    second.manual()
                    while (second.busy) delay(10)
                    assertEquals(1, calls.get())
                    assertEquals("CURRENT", second.status)
                    second.close()
                }
            }
        } finally {
            scope.cancel()
            context.deleteSharedPreferences(name)
        }
    }

    @Test fun failedExportKeepsVerifiedDownloadAndOnlyMatchingInstallResultUnlocksIt() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val prefsName = "next_update_test_${UUID.randomUUID()}"
        val prefs = context.getSharedPreferences(prefsName, Context.MODE_PRIVATE)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val apk = File.createTempFile("fixture-update-", ".apk", context.cacheDir)
        val tag = "weave-next-v0.4.0-rc8"
        val name = "Weave-Next-0.4.0-rc8-build114-arm64-v8a.apk"
        val release = requireNotNull(NextRelease.parse(tag, false, true, "0.4.0-rc7", name,
            "sha256:" + "0".repeat(64), 1L, "https://github.com/${NextRelease.REPO}/releases/download/$tag/$name"))
        var installs = 0
        var saves = 0
        val controller = NextUpdateController(context, scope, { InstalledNextPackage(113, NextRelease.ARM64) }, preferenceStore = { prefs },
            downloadApk = { _, _, _ -> apk },
            installApk = { _, _, _ -> ++installs; 43 },
            saveApk = { _, _, _, _ -> ++saves; throw IOException("fixture write failure") },
        ) { _, _, _ -> true to release }
        try {
            phase("fetch and stage fixture") {
                withContext(Dispatchers.Main) {
                    controller.foreground()
                    while (controller.busy) delay(10)
                    controller.prepare(NextApkAction.SAVE)
                    while (controller.busy) delay(10)
                    assertTrue(controller.staged)
                    assertEquals(NextApkAction.SAVE, controller.takeVerifiedAction())
                    assertNull(controller.takeVerifiedAction())
                    assertEquals(0, installs)
                }
            }
            phase("failed document save and installer ownership") {
                withContext(Dispatchers.Main) {
                    controller.save(Uri.parse("content://fixture.invalid/document/unused"))
                    while (controller.busy) delay(10)
                    assertEquals("SAVE_FAILED", controller.status)
                    assertTrue(controller.staged)
                    assertTrue(apk.isFile)

                    controller.install()
                    while (controller.busy) delay(10)
                    controller.installResult(NextInstallResults.Result(42, PackageInstaller.STATUS_FAILURE))
                    assertEquals("INSTALLING", controller.status)
                    controller.install()
                    controller.save(Uri.parse("content://fixture.invalid/document/unused"))
                    assertEquals(1, installs)
                    assertEquals(1, saves)

                    controller.installResult(NextInstallResults.Result(43, PackageInstaller.STATUS_FAILURE_ABORTED))
                    assertEquals("INSTALL_FAILED", controller.status)
                    assertNull(controller.installSessionId)
                    assertTrue(controller.staged)
                }
            }
        } finally {
            withContext(Dispatchers.Main) { controller.close() }
            scope.cancel()
            context.deleteSharedPreferences(prefsName)
        }
    }

    @Test fun onlyVerifiedExplicitChoiceIsHandedOffOnceAndCancelledInstallReusesDownload() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val prefsName = "next_update_test_${UUID.randomUUID()}"
        val prefs = context.getSharedPreferences(prefsName, Context.MODE_PRIVATE)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val apk = File.createTempFile("fixture-update-", ".apk", context.cacheDir)
        val release = fixtureNextRelease()
        var downloads = 0
        var installs = 0
        val downloading = CompletableDeferred<Unit>()
        val controller = NextUpdateController(context, scope, { InstalledNextPackage(122, NextRelease.ARM64) }, preferenceStore = { prefs },
            downloadApk = { _, _, _ ->
                if (++downloads == 1) throw IOException("verification failed")
                downloading.await()
                apk
            },
            installApk = { _, _, _ -> 50 + ++installs },
        ) { _, _, _ -> true to release }
        try {
            phase("only the explicit verified action reaches the installer") {
                withContext(Dispatchers.Main) {
                    controller.foreground()
                    while (controller.busy) delay(10)
                    assertNull(controller.takeVerifiedAction())
                    controller.prepare(NextApkAction.INSTALL)
                    while (controller.busy) delay(10)
                    assertEquals("VERIFY_FAILED", controller.status)
                    assertFalse(controller.staged)
                    assertNull(controller.takeVerifiedAction())
                    controller.prepare(NextApkAction.INSTALL)
                    controller.prepare(NextApkAction.SAVE)
                    assertNull(controller.takeVerifiedAction())
                    downloading.complete(Unit)
                    while (controller.busy) delay(10)
                    // A recomposition or second tap cannot replace an already verified intent.
                    controller.prepare(NextApkAction.SAVE)
                    assertEquals(NextApkAction.INSTALL, controller.takeVerifiedAction())
                    assertNull(controller.takeVerifiedAction())
                    controller.installPermissionNeeded()
                    controller.foreground()
                    assertEquals("INSTALL_PERMISSION", controller.status)
                    assertEquals(0, installs)
                    assertNull(controller.takeVerifiedAction())

                    controller.prepare(NextApkAction.INSTALL)
                    assertEquals(NextApkAction.INSTALL, controller.takeVerifiedAction())
                    controller.install()
                    while (controller.busy) delay(10)
                    val confirmation = NextInstallResults.Result(51, PackageInstaller.STATUS_PENDING_USER_ACTION,
                        android.content.Intent("fixture.confirm"))
                    controller.installResult(confirmation)
                    assertEquals(51, controller.pendingConfirm?.first)
                    controller.consumePendingConfirm(51, true)
                    controller.installResult(confirmation)
                    assertNull(controller.pendingConfirm)
                    controller.installResult(NextInstallResults.Result(51, PackageInstaller.STATUS_FAILURE_ABORTED))
                    assertTrue(controller.staged)
                    assertNull(controller.takeVerifiedAction())
                    controller.prepare(NextApkAction.INSTALL)
                    assertEquals(NextApkAction.INSTALL, controller.takeVerifiedAction())
                    controller.install()
                    while (controller.busy) delay(10)
                    assertEquals(2, installs)
                    assertEquals(2, downloads)
                    controller.installResult(NextInstallResults.Result(52, PackageInstaller.STATUS_SUCCESS))
                    assertFalse(controller.staged)
                    assertFalse(apk.exists())
                    assertNull(controller.release)
                }
            }
        } finally {
            withContext(Dispatchers.Main) { controller.close() }
            scope.cancel()
            apk.delete()
            context.deleteSharedPreferences(prefsName)
        }
    }

    @Test fun evictedUpdateCanBeDownloadedAgainWithoutClosingSettings() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val prefsName = "next_update_test_${UUID.randomUUID()}"
        val prefs = context.getSharedPreferences(prefsName, Context.MODE_PRIVATE)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val releases = List(4) { File.createTempFile("fixture-update-", ".apk", context.cacheDir) }
        val release = fixtureNextRelease()
        var downloads = 0
        val controller = NextUpdateController(context, scope, { InstalledNextPackage(122, NextRelease.ARM64) }, preferenceStore = { prefs },
            downloadApk = { _, _, _ -> releases[downloads++] },
            installApk = { _, _, apk -> if (!apk.isFile) throw IOException("cache eviction") else 77 },
            saveApk = { _, _, apk, _ -> if (!apk.isFile) throw IOException("cache eviction") },
        ) { _, _, _ -> true to release }
        try {
            phase("recover from eviction before a repeated tap and during both handoffs") {
                withContext(Dispatchers.Main) {
                    controller.foreground()
                    while (controller.busy) delay(10)
                    controller.prepare(NextApkAction.INSTALL)
                    while (controller.busy) delay(10)
                    assertEquals(NextApkAction.INSTALL, controller.takeVerifiedAction())
                    assertTrue(releases[0].delete())

                    controller.prepare(NextApkAction.INSTALL)
                    while (controller.busy) delay(10)
                    assertEquals(2, downloads)
                    assertEquals(NextApkAction.INSTALL, controller.takeVerifiedAction())
                    assertTrue(releases[1].delete())
                    controller.install()
                    while (controller.busy) delay(10)
                    assertEquals("RETRY_DOWNLOAD", controller.status)
                    assertFalse(controller.staged)

                    controller.prepare(NextApkAction.SAVE)
                    while (controller.busy) delay(10)
                    assertEquals(3, downloads)
                    assertEquals(NextApkAction.SAVE, controller.takeVerifiedAction())
                    assertTrue(releases[2].delete())
                    controller.save(Uri.parse("content://fixture.invalid/document/unused"))
                    while (controller.busy) delay(10)
                    assertEquals("RETRY_DOWNLOAD", controller.status)
                    assertFalse(controller.staged)

                    controller.prepare(NextApkAction.INSTALL)
                    while (controller.busy) delay(10)
                    assertEquals(4, downloads)
                    assertEquals(NextApkAction.INSTALL, controller.takeVerifiedAction())
                    controller.install()
                    while (controller.busy) delay(10)
                    assertEquals(77, controller.installSessionId)
                }
            }
        } finally {
            withContext(Dispatchers.Main) { controller.close() }
            scope.cancel()
            releases.forEach { it.delete() }
            context.deleteSharedPreferences(prefsName)
        }
    }

    @Test fun manualRefreshRetainsOnlyAStillAvailableVerifiedDownload() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val prefsName = "next_update_test_${UUID.randomUUID()}"
        val prefs = context.getSharedPreferences(prefsName, Context.MODE_PRIVATE)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val apk = File.createTempFile("fixture-update-", ".apk", context.cacheDir)
        val release = fixtureNextRelease()
        val replaced = requireNotNull(NextRelease.parse(release.tag, false, false, "0.4.0",
            release.name, "sha256:" + "1".repeat(64), release.size, release.url))
        var checks = 0
        val controller = NextUpdateController(context, scope, { InstalledNextPackage(122, NextRelease.ARM64) }, preferenceStore = { prefs },
            downloadApk = { _, _, _ -> apk },
        ) { _, _, _ ->
            when (++checks) {
                1 -> true to release
                2 -> throw IOException("fixture network outage")
                3 -> true to fixtureNextRelease()
                4 -> true to replaced
                else -> error("Unexpected update check")
            }
        }
        try {
            phase("recheck after a verified save is dismissed") {
                withContext(Dispatchers.Main) {
                    controller.foreground()
                    while (controller.busy) delay(10)
                    controller.prepare(NextApkAction.SAVE)
                    while (controller.busy) delay(10)
                    controller.manual()
                    assertEquals(1, checks)
                    assertEquals(NextApkAction.SAVE, controller.takeVerifiedAction())

                    controller.manual()
                    while (controller.busy) delay(10)
                    assertEquals("NETWORK", controller.status)
                    assertTrue(controller.staged)
                    assertTrue(apk.isFile)

                    controller.manual()
                    while (controller.busy) delay(10)
                    assertEquals("VERIFIED", controller.status)
                    assertTrue(controller.staged)
                    assertTrue(apk.isFile)

                    controller.manual()
                    while (controller.busy) delay(10)
                    assertEquals(4, checks)
                    assertEquals("AVAILABLE", controller.status)
                    assertEquals(replaced.digest, controller.release?.digest)
                    assertFalse(controller.staged)
                    assertFalse(apk.exists())
                    assertNull(controller.takeVerifiedAction())
                }
            }
        } finally {
            withContext(Dispatchers.Main) { controller.close() }
            scope.cancel()
            apk.delete()
            context.deleteSharedPreferences(prefsName)
        }
    }

    @Test fun manualRefreshRemovesAnOutdatedAutomaticNotice() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val prefsName = "next_update_test_${UUID.randomUUID()}"
        val prefs = context.getSharedPreferences(prefsName, Context.MODE_PRIVATE)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val release = fixtureNextRelease()
        val calls = AtomicInteger()
        val controller = NextUpdateController(context, scope, { InstalledNextPackage(122, NextRelease.ARM64) }, preferenceStore = { prefs }) { _, _, _ ->
            true to release.takeIf { calls.incrementAndGet() == 1 }
        }
        try {
            phase("manual result retires stale automatic notice") {
                withContext(Dispatchers.Main) {
                    controller.foreground()
                    while (controller.busy) delay(10)
                    assertEquals(release, controller.notice)
                    controller.manual()
                    while (controller.busy) delay(10)
                    assertEquals("CURRENT", controller.status)
                    assertNull(controller.release)
                    assertNull(controller.notice)
                }
            }
        } finally {
            withContext(Dispatchers.Main) { controller.close() }
            scope.cancel()
            context.deleteSharedPreferences(prefsName)
        }
    }

    @Test fun installedAbiRejectsForeignFeedAndRestoredReleaseWithoutLosingCurrentSelection() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val prefsName = "next_update_abi_test_" + UUID.randomUUID()
        val prefs = context.getSharedPreferences(prefsName, Context.MODE_PRIVATE)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val version = BuildConfig.VERSION_NAME
        val build = BuildConfig.VERSION_CODE
        val tag = "weave-next-v$version"
        fun release(abi: String): NextRelease {
            val name = "Weave-Next-$version-build" + (build + 1) + "-$abi.apk"
            return requireNotNull(NextRelease.parse(tag, false, version.contains("-rc"), version, name,
                "sha256:" + "a".repeat(64), 1L,
                "https://github.com/" + NextRelease.REPO + "/releases/download/$tag/$name", abi))
        }
        val arm = release(NextRelease.ARM64)
        val x86 = release(NextRelease.X86_64)
        val legacyArm = JSONObject().put("tag", arm.tag).put("name", arm.name)
            .put("digest", "sha256:" + arm.digest).put("size", arm.size).put("url", arm.url)
        val calls = AtomicInteger()
        val controllers = mutableListOf<NextUpdateController>()
        fun controller(abi: String, fetch: suspend (String, Int, String) -> Pair<Boolean, NextRelease?>) =
            NextUpdateController(context, scope, { InstalledNextPackage(build, abi) },
                preferenceStore = { prefs }, fetchLatest = fetch).also { controllers.add(it) }
        suspend fun settle(c: NextUpdateController) {
            while (c.busy) delay(10)
        }
        try {
            assertTrue(prefs.edit().putBoolean("automatic", false).putString("release", legacyArm.toString()).commit())
            phase("legacy ARM64 record remains readable only by the same ABI") {
                withContext(Dispatchers.Main) {
                    val legacy = controller(NextRelease.ARM64) { _, _, _ -> error("opted out") }
                    legacy.foreground(); settle(legacy)
                    assertEquals(arm.name, legacy.release?.name)
                    legacy.close()
                    val c = controller(NextRelease.X86_64) { _, localBuild, abi ->
                        assertEquals(build, localBuild)
                        assertEquals(NextRelease.X86_64, abi)
                        true to if (calls.incrementAndGet() == 1) arm else x86
                    }
                    c.foreground(); settle(c)
                    assertTrue(c.eligible)
                    assertNull(c.release)
                    c.manual(); settle(c)
                    assertEquals("INVALID_FEED", c.status)
                    assertNull(c.release)
                    assertNull(c.notice)
                    c.manual(); settle(c)
                    assertEquals(x86.name, c.release?.name)
                    assertEquals(NextRelease.X86_64, JSONObject(prefs.getString("release", null)!!).getString("abi"))
                    c.close()
                    val reopened = controller(NextRelease.X86_64) { _, _, _ -> error("opted out") }
                    reopened.foreground(); settle(reopened)
                    assertEquals(x86.name, reopened.release?.name)
                    reopened.close()
                    val wrong = controller(NextRelease.ARM64) { _, _, _ -> error("opted out") }
                    wrong.foreground(); settle(wrong)
                    assertNull(wrong.release)
                    assertEquals(2, calls.get())
                }
            }
        } finally {
            withContext(Dispatchers.Main) { controllers.forEach(NextUpdateController::close) }
            scope.cancel()
            context.deleteSharedPreferences(prefsName)
        }
    }

    @Test fun stalePickerResultDoesNotTouchDocumentProvider() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        try {
            withContext(Dispatchers.Main) {
                val controller = NextUpdateController(context, scope)
                controller.save(Uri.parse("content://absent.invalid/document/untouched"))
                assertEquals("RETRY_DOWNLOAD", controller.status)
                assertFalse(controller.staged)
                assertFalse(controller.busy)
            }
        } finally { scope.cancel() }
    }
}
