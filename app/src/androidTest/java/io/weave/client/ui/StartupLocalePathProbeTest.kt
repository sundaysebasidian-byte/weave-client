package io.weave.client.ui

import android.app.Application
import android.app.LocaleManager
import android.os.Debug
import android.os.ParcelFileDescriptor
import android.os.LocaleList
import android.os.SystemClock
import android.util.Log
import androidx.test.platform.app.InstrumentationRegistry
import io.weave.client.WeaveLocales
import io.weave.client.data.ProfileStorage
import io.weave.client.data.RuntimeSettingsStore
import io.weave.client.domain.WeaveLanguage
import org.junit.Assert.assertEquals
import org.junit.Test

/** Android 13+ acceptance-only local startup path. Measures actual profile/locale operations, not first frame. */
class StartupLocalePathProbeTest {
    private fun fixture(): Application {
        val runner = InstrumentationRegistry.getInstrumentation()
        val app = runner.targetContext.applicationContext as Application
        check(app.packageName == "io.weave.client.next.acceptance")
        check(InstrumentationRegistry.getArguments().getString("weaveIsolatedEmulator") == "1")
        fun shell(line: String): String = ParcelFileDescriptor.AutoCloseInputStream(runner.uiAutomation.executeShellCommand(line))
            .bufferedReader().use { it.readText().trim() }
        check(shell("getprop ro.kernel.qemu") == "1")
        check(shell("settings get global airplane_mode_on") == "1")
        check(shell("ip route").lineSequence().none { it.startsWith("default ") })
        return app
    }

    private fun fixtureFavorites() = (0 until 96).mapTo(linkedSetOf()) { "synthetic-local-favorite-$it" }

    @Test fun prepareSyntheticAlreadyMigratedProfile() {
        val app = fixture()
        val manager = checkNotNull(app.getSystemService(LocaleManager::class.java))
        manager.applicationLocales = LocaleList.forLanguageTags("en")
        val store = RuntimeSettingsStore(app)
        store.setLanguage(WeaveLanguage.ENGLISH)
        store.setFavoriteNodeIds(fixtureFavorites())
        store.markLocaleMigrated()
    }

    @Test fun readColdStartupProfileOnce() {
        val app = fixture()
        // The driver prepares data in a previous process, then starts this method after force-stop.
        // Do not access runtime settings or its XML before the measured call in this process.
        val t0 = SystemClock.elapsedRealtimeNanos()
        val cpu0 = Debug.threadCpuTimeNanos()
        ProfileStorage.access(app) { WeaveLocales.syncFromSystem(app) }
        val cpu1 = Debug.threadCpuTimeNanos()
        val t1 = SystemClock.elapsedRealtimeNanos()
        val released = PackagedAppLocale.observe(app)
        val profile = StartupProfile.read(app)
        val t2 = SystemClock.elapsedRealtimeNanos()
        assertEquals(null, released)
        assertEquals(WeaveLanguage.ENGLISH, profile.settings.explicitLanguage)
        assertEquals(fixtureFavorites(), profile.settings.favorites)
        assertEquals(emptyList<Any>(), profile.routes)
        assertEquals(false, profile.recovery.safeMode)
        Log.i("WeaveLocaleProbe", "sync_wall_ns=${t1-t0} sync_cpu_ns=${cpu1-cpu0} initial_local_profile_wall_ns=${t2-t0}")
    }

    @Test fun preserveLegacyMigrationAndUnsupportedSystemLanguage() {
        val app = fixture()
        val manager = checkNotNull(app.getSystemService(LocaleManager::class.java))
        val store = RuntimeSettingsStore(app)
        // A supported explicit system choice is projected to the legacy string and starts Home.
        manager.applicationLocales = LocaleList.forLanguageTags("ja")
        ProfileStorage.access(app) { WeaveLocales.syncFromSystem(app) }
        assertEquals(WeaveLanguage.JAPANESE, StartupProfile.read(app).settings.explicitLanguage)
        // Regional copy has its own observer. Legacy synchronization must not overwrite the selection.
        manager.applicationLocales = LocaleList.forLanguageTags("ar-EG")
        ProfileStorage.access(app) { WeaveLocales.syncFromSystem(app) }
        assertEquals("ar-EG", manager.applicationLocales.toLanguageTags())
        assertEquals(WeaveLanguage.JAPANESE, StartupProfile.read(app).settings.explicitLanguage)
        assertEquals("ar-EG", PackagedAppLocale.observe(app)?.tag)
        // Restore the fixed benchmark input through the ordinary app store.
        manager.applicationLocales = LocaleList.forLanguageTags("en")
        ProfileStorage.access(app) { WeaveLocales.syncFromSystem(app) }
        assertEquals(WeaveLanguage.ENGLISH, StartupProfile.read(app).settings.explicitLanguage)
    }
}
