package io.weave.client.data

import io.weave.client.domain.AutomaticStrategy
import io.weave.client.domain.RoutingMode
import io.weave.client.domain.StrategyScope
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Test

class RoutingPresetsTest {
    private val base = RoutingPreset(RoutingMode.RULE, true, AutomaticStrategy.LOWEST_LATENCY, StrategyScope.PER_SUBSCRIPTION)

    @Test fun globalQuickChoiceNeverOverwritesTheLastRulePreference() {
        val global = quickRoutingPreset(mainland = false)
        assertEquals(null, global.domesticDirect)
        for (enabled in listOf(false, true)) {
            val initial = base.copy(domesticDirect = enabled)
            val saved = global.resolve(initial)
            assertEquals(initial.copy(mode = RoutingMode.GLOBAL), saved)
            // The return button and Home dial both only change the mode, even after a reload.
            val reloaded = RoutingPreset.decode(saved.encode())
            assertEquals(initial, RoutingPresetOverride(mode = RoutingMode.RULE).resolve(reloaded))
            assertEquals(base, quickRoutingPreset(mainland = true).resolve(reloaded))
        }
    }

    @Test fun sparseOverrideInheritsUncheckedFieldsAndPreservesExplicitFalse() {
        val next = RoutingPresetOverride(domesticDirect = false, strategy = AutomaticStrategy.FAILOVER).resolve(base)
        assertEquals(base.copy(domesticDirect = false, strategy = AutomaticStrategy.FAILOVER), next)
        assertEquals(listOf("国内智能直连", "自动节点策略"), base.changesTo(next).map { it.label })
        assertEquals(listOf("未开启", "故障切换"), base.changesTo(next).map { it.after })
        assertEquals(emptyList<RoutingPreset.Change>(), base.changesTo(RoutingPresetOverride().resolve(base)))
    }

    @Test fun typedDocumentsContainNoProviderValuesAndRoundTripAllRoutingModes() {
        for (mode in RoutingMode.entries) {
            val preset = base.copy(mode = mode)
            val encoded = preset.encode()
            assertFalse(encoded.contains("://"))
            assertEquals(preset, RoutingPreset.decode(encoded))
        }
    }

    @Test fun corruptOrUnrecognizedRecordsNeverResolveToLiveSettings() {
        val good = base.encode()
        for (bad in listOf("", good + ":extra", good.replace("RULE", "arbitrary"), good.replace("true", "1"),
            good.replace("PER_SUBSCRIPTION", "foreign"))) {
            assertThrows(IllegalArgumentException::class.java) { RoutingPreset.decode(bad) }
        }
    }
}
