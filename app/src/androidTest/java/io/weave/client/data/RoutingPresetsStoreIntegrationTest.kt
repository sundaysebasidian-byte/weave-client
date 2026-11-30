package io.weave.client.data

import android.content.Context
import android.content.ContextWrapper
import android.content.pm.ApplicationInfo
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.weave.client.domain.AutomaticStrategy
import io.weave.client.domain.RoutingMode
import io.weave.client.domain.StrategyScope
import java.io.File
import java.nio.file.Files
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class RoutingPresetsStoreIntegrationTest {
    @Test fun twoLocalSlotsPersistAndPriorPresetCanRestoreTheFourActiveFields() {
        withStore { context, store ->
            val initial = store.routingPresetSnapshot()
            val a = initial.active.copy(mode = RoutingMode.GLOBAL, domesticDirect = false, strategy = AutomaticStrategy.FAILOVER)
            val b = initial.active.copy(scope = StrategyScope.CROSS_SUBSCRIPTION)
            store.saveRoutingPresetSlot(initial, RoutingPresetSlot.A, a)
            val withA = store.routingPresetSnapshot()
            store.saveRoutingPresetSlot(withA, RoutingPresetSlot.B, b)
            val recreatedStore = RuntimeSettingsStore(context)
            val withBoth = recreatedStore.routingPresetSnapshot()
            assertEquals(mapOf(RoutingPresetSlot.A to a, RoutingPresetSlot.B to b), withBoth.slots)
            assertEquals(initial.active, withBoth.active)
            assertThrows(StaleProfileEditor::class.java) { store.applyRoutingPresetSnapshot(withA, a) }
            store.applyRoutingPresetSnapshot(withBoth, a)
            val switched = recreatedStore.routingPresetSnapshot()
            assertEquals(a, switched.active)
            assertEquals(initial.active, switched.previous)
            assertEquals(a.mode, recreatedStore.runtimeRoutingSnapshot().mode)
            assertEquals(a.strategy, recreatedStore.runtimeRoutingSnapshot().network.automaticStrategy)
            assertThrows(StaleProfileEditor::class.java) { store.applyRoutingPresetSnapshot(withBoth, b) }
            store.applyRoutingPresetSnapshot(switched, checkNotNull(switched.previous))
            assertEquals(initial.active, recreatedStore.routingPresetSnapshot().active)
            assertEquals(a, recreatedStore.routingPresetSnapshot().previous)
        }
    }

    @Test fun manualSettingsChangeCannotBeReplacedByAnOlderReview() {
        withStore { _, store ->
            val before = store.routingPresetSnapshot()
            store.setRoutingMode(RoutingMode.DIRECT)
            val staleNext = before.active.copy(mode = RoutingMode.GLOBAL)
            assertThrows(StaleProfileEditor::class.java) { store.applyRoutingPresetSnapshot(before, staleNext) }
            assertThrows(StaleProfileEditor::class.java) { store.saveRoutingPresetSlot(before, RoutingPresetSlot.A, staleNext) }
            assertEquals(RoutingMode.DIRECT, store.routingPresetSnapshot().active.mode)
            assertTrue(store.routingPresetSnapshot().slots.isEmpty())
        }
    }

    private fun withStore(run: (Context, RuntimeSettingsStore) -> Unit) {
        val base = InstrumentationRegistry.getInstrumentation().targetContext
        val dir = Files.createTempDirectory(base.cacheDir.toPath(), "weave-routing-presets").toFile()
        val context = object : ContextWrapper(base) {
            override fun getApplicationContext(): Context = this
            override fun getNoBackupFilesDir(): File = dir
            override fun getApplicationInfo(): ApplicationInfo =
                ApplicationInfo(base.applicationInfo).apply { dataDir = dir.absolutePath }
        }
        try { run(context, RuntimeSettingsStore(context)) }
        finally { dir.deleteRecursively() }
    }
}
