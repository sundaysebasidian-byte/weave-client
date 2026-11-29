package io.weave.client.core.engine

import io.weave.client.core.vpn.RuntimeFailure
import io.weave.client.core.vpn.RuntimeFailureException
import io.weave.client.domain.RoutingMode
import io.weave.client.routing.LocalRouteRule
import io.weave.client.routing.LocalRuleAction
import io.weave.client.routing.LocalRuleType
import java.io.IOException
import java.util.concurrent.CancellationException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Test

class RuntimeLocalRulesTest {
    @Test fun anOrdinaryReadFailureStopsPreparationWithSanitizedRecoveryInformation() {
        val failure = assertThrows(RuntimeFailureException::class.java) {
            compileRuntimeLocalRules(RoutingMode.RULE) { throw IOException("synthetic filesystem path") }
        }
        assertEquals("local_rule_configuration_failed", RuntimeFailure.code(failure))
        assertEquals(RuntimeFailure.of(failure).message, failure.message)
        assertNull(failure.cause)
    }

    @Test fun genuinelyEmptyLibraryAndValidRulesKeepTheirExistingMeaning() {
        assertEquals(emptyList<String>(), compileRuntimeLocalRules(RoutingMode.RULE) { emptyList() })
        val rule = LocalRouteRule(type = LocalRuleType.DOMAIN, value = "shop.example.com", action = LocalRuleAction.DIRECT)
        assertEquals(listOf("DOMAIN,shop.example.com,DIRECT"), compileRuntimeLocalRules(RoutingMode.RULE) { listOf(rule) })
    }

    @Test fun cancellationIsNotReportedAsAStorageError() {
        val canceled = CancellationException()
        val thrown = assertThrows(CancellationException::class.java) {
            compileRuntimeLocalRules(RoutingMode.RULE) { throw canceled }
        }
        assertSame(canceled, thrown)
    }

    @Test fun modesThatDoNotUseLocalRulesDoNotReadThem() {
        for (mode in listOf(RoutingMode.DIRECT, RoutingMode.GLOBAL)) {
            var read = false
            val rules = compileRuntimeLocalRules(mode) { read = true; emptyList() }
            assertEquals(emptyList<String>(), rules)
            assertFalse("non-rule mode touched local storage", read)
        }
    }
}
