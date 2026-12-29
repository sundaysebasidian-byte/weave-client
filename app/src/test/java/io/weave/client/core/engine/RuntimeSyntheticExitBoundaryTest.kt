package io.weave.client.core.engine
import org.junit.Assert.*
import org.junit.Test

class RuntimeSyntheticExitBoundaryTest {
    @Test fun explicitlyRejectedOrAppDirectMembersAreNeverRealProviderNodes() {
        for (member in listOf("REJECT-DROP", " reject-drop ", "WEAVE-DIRECT", "weave-direct")) {
            assertFalse(member, RuntimeProxyGroupReadiness.isReady(member, setOf(member), "Selector"))
            for (type in listOf("url-test", "Fallback", "LoadBalance")) {
                assertFalse("$type $member", RuntimeProxyGroupReadiness.isReady(null, setOf(member), type))
            }
        }
    }
    @Test fun realPrefixedProviderNameAndMixedAutomaticMembershipRemainValid() {
        val actual="weave:12345678:REJECT-DROP"
        assertTrue(RuntimeProxyGroupReadiness.isReady(actual, setOf(actual, "REJECT-DROP"), "Selector"))
        assertTrue(RuntimeProxyGroupReadiness.isReady("WEAVE-DIRECT", setOf("WEAVE-DIRECT", actual), "URLTest"))
        assertFalse(RuntimeProxyGroupReadiness.isReady("WEAVE-DIRECT", setOf("WEAVE-DIRECT", actual), "Selector"))
        assertTrue(RuntimeProxyGroupReadiness.isReady("Tokyo", setOf("Tokyo"), "Selector"))
    }
}
