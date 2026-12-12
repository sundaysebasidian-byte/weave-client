package io.weave.client.data

import io.weave.client.domain.AutomaticStrategy
import io.weave.client.domain.RoutingMode
import io.weave.client.domain.StrategyScope

internal enum class RoutingPresetSlot { A, B }

internal data class RoutingPreset(
    val mode: RoutingMode,
    val domesticDirect: Boolean,
    val strategy: AutomaticStrategy,
    val scope: StrategyScope,
) {
    fun encode(): String = listOf(mode.name, domesticDirect, strategy.name, scope.name).joinToString(":")

    fun changesTo(next: RoutingPreset): List<Change> = buildList {
        fun addChange(label: String, before: String, after: String) {
            if (before != after) add(Change(label, before, after))
        }
        addChange("运行模式", mode.label, next.mode.label)
        addChange("国内智能直连", toggleLabel(domesticDirect), toggleLabel(next.domesticDirect))
        addChange("自动节点策略", strategy.label, next.strategy.label)
        addChange("策略组范围", scope.label, next.scope.label)
    }

    data class Change(val label: String, val before: String, val after: String)

    companion object {
        fun toggleLabel(enabled: Boolean): String = if (enabled) "已开启" else "未开启"

        fun decode(raw: String): RoutingPreset {
            val fields = raw.split(':', limit = 5)
            require(fields.size == 4)
            return RoutingPreset(
                RoutingMode.valueOf(fields[0]), fields[1].toBooleanStrict(),
                AutomaticStrategy.valueOf(fields[2]), StrategyScope.valueOf(fields[3]),
            )
        }
    }
}

/** Missing fields inherit strictly from the captured local starting point. */
internal data class RoutingPresetOverride(
    val mode: RoutingMode? = null,
    val domesticDirect: Boolean? = null,
    val strategy: AutomaticStrategy? = null,
    val scope: StrategyScope? = null,
) {
    fun resolve(base: RoutingPreset): RoutingPreset = RoutingPreset(
        mode ?: base.mode, domesticDirect ?: base.domesticDirect,
        strategy ?: base.strategy, scope ?: base.scope,
    )
}

/** Global is a mode, not an instruction to overwrite the user's rule-mode preference. */
internal fun quickRoutingPreset(mainland: Boolean): RoutingPresetOverride =
    if (mainland) RoutingPresetOverride(mode = RoutingMode.RULE, domesticDirect = true)
    else RoutingPresetOverride(mode = RoutingMode.GLOBAL)

internal data class RoutingPresetSnapshot(
    val active: RoutingPreset,
    val slots: Map<RoutingPresetSlot, RoutingPreset>,
    val previous: RoutingPreset?,
    val epoch: String,
)
