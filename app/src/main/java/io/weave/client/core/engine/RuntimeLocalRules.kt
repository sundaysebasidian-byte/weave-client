package io.weave.client.core.engine

import io.weave.client.core.vpn.RuntimeFailure
import io.weave.client.core.vpn.fail
import io.weave.client.domain.RoutingMode
import io.weave.client.routing.LocalRouteRule
import io.weave.client.routing.LocalRuleCompiler
import kotlinx.coroutines.CancellationException

/** An unreadable rules file is not an empty rules list. Do not prepare that candidate. */
internal fun compileRuntimeLocalRules(mode: RoutingMode, read: () -> List<LocalRouteRule>): List<String> {
    if (mode != RoutingMode.RULE) return emptyList()
    val rules = try {
        read()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        fail(RuntimeFailure.LOCAL_RULE_CONFIGURATION)
    }
    return LocalRuleCompiler.compile(rules)
}
