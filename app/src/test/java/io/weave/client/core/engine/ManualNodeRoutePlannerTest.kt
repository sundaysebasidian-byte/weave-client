package io.weave.client.core.engine

import io.weave.client.domain.*
import org.junit.Assert.*
import org.junit.Test

class ManualNodeRoutePlannerTest {
    @Test fun aManualNodeNeverReplacesAnImplicitOrCrossProvider() {
        for (scope in StrategyScope.entries) {
            val baseline = MihomoRuntimePlanner.plan(emptyList(), RoutingMode.GLOBAL, null, listOf("regular"), strategyScope=scope)
            assertEquals(baseline, MihomoRuntimePlanner.plan(emptyList(), RoutingMode.GLOBAL, null,
                listOf("manual","regular"), strategyScope=scope, explicitOnlySubscriptionIds=setOf("manual")))
        }
        val only = MihomoRuntimePlanner.plan(emptyList(), RoutingMode.GLOBAL, null, listOf("manual"),
            strategyScope=StrategyScope.CROSS_SUBSCRIPTION, explicitOnlySubscriptionIds=setOf("manual"))
        assertTrue(only.activeSubscriptionIds.isEmpty())
        assertFalse(only.usesCrossSubscriptionGroup)
    }
    @Test fun explicitlySelectedManualExitCanBeLoadedWithoutBecomingAutomatic() {
        val target = RouteTarget(RouteKind.FIXED, "test", "manual", "node-id")
        val plan = MihomoRuntimePlanner.plan(emptyList(), RoutingMode.GLOBAL, target, listOf("manual","regular"),
            strategyScope=StrategyScope.CROSS_SUBSCRIPTION, explicitOnlySubscriptionIds=setOf("manual"))
        assertEquals(target, plan.effectiveDefaultTarget)
        assertEquals(setOf("manual"), plan.activeSubscriptionIds)
        assertTrue(plan.automaticSubscriptionIds.isEmpty())
    }
}
