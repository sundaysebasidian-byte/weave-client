package io.weave.client.policy

import org.junit.Assert.*
import org.junit.Test

class PolicyModuleReviewTest {
    private fun rule(key: String, action: PolicyRuleAction = PolicyRuleAction.DEFAULT) =
        PolicyRule(PolicyRuleType.DOMAIN, key, action)
    private val before = PolicyPack("main","Test", 1, "", "local", listOf(rule("a"),rule("b"),rule("a")),
        "aa", PolicyPackIntegrity.VERIFIED_SIGNATURE, "Ed25519", "AQID", "signature", active=true)
    @Test fun downgradeKeyStrippingAndReplacementRejected() {
        for (pack in listOf(before.copy(version=1), before.copy(version=2,integrity=PolicyPackIntegrity.UNSIGNED_REVIEW),
            before.copy(version=2,signaturePublicKey="AQIE"))) {
            assertThrows(IllegalArgumentException::class.java) { PolicyModuleReview(before, pack, "") }
        }
    }
    @Test fun duplicatesDoNotInflateCapabilityCounts() {
        val next = before.copy(version = 2, rules = listOf(rule("a"), rule("a")))
        val review = PolicyModuleReview(before, next, "")
        val capability = review.capabilities.single()
        assertEquals(2, capability.before)
        assertEquals(PolicyPackCompiler.compile(listOf(next.copy(active = true))).size, capability.after)
        assertEquals(1, capability.after)
    }

    @Test fun reviewShowsPermissionsMultiplicityReorderAndStaleActivation() {
        val next = before.copy(version=2, rules=listOf(rule("b"),rule("a"),rule("c",PolicyRuleAction.REJECT)))
        val r = PolicyModuleReview(before, next, "")
        assertTrue(r.orderChanged)
        assertEquals(listOf(rule("c",PolicyRuleAction.REJECT)),r.added)
        assertEquals(listOf(rule("a")),r.removed)
        assertEquals(listOf(
            PolicyModuleReview.Capability(PolicyRuleType.DOMAIN, PolicyRuleAction.DEFAULT, 2, 2),
            PolicyModuleReview.Capability(PolicyRuleType.DOMAIN, PolicyRuleAction.REJECT, 0, 1),
        ), r.capabilities)
        assertTrue(r.matches(before))
        assertFalse(r.matches(before.copy(active=false)))
        assertFalse(r.matches(before.copy(sha256="new")))
        assertEquals(64,r.signerFingerprint?.length)
    }

    @Test fun comparesScopeAndActionTogetherWithoutDisplayingRuleValues() {
        val old = before.copy(rules = listOf(
            rule("example.invalid", PolicyRuleAction.DIRECT),
            rule("blocked.invalid", PolicyRuleAction.REJECT),
        ))
        val next = old.copy(version = 2, rules = listOf(
            PolicyRule(PolicyRuleType.PROCESS_NAME, "com.example.browser", PolicyRuleAction.DIRECT),
            rule("example.invalid", PolicyRuleAction.DIRECT),
        ))
        val review = PolicyModuleReview(old, next, "")
        assertEquals(listOf(
            PolicyModuleReview.Capability(PolicyRuleType.DOMAIN, PolicyRuleAction.DIRECT, 1, 1),
            PolicyModuleReview.Capability(PolicyRuleType.DOMAIN, PolicyRuleAction.REJECT, 1, 0),
            PolicyModuleReview.Capability(PolicyRuleType.PROCESS_NAME, PolicyRuleAction.DIRECT, 0, 1),
        ), review.capabilities)
        assertFalse(review.capabilities.toString().contains("com.example.browser"))
        assertFalse(review.capabilities.toString().contains("blocked.invalid"))
    }

    @Test fun warnsOnlyWhenImportWillReplaceAnEnabledVersion() {
        val next = before.copy(version = 2, active = false)
        assertTrue(PolicyModuleReview(before, next, "").replacesActiveVersion)
        assertFalse(PolicyModuleReview(before.copy(active = false), next, "").replacesActiveVersion)
        val firstInstall = PolicyModuleReview(null, next, "")
        assertFalse(firstInstall.replacesActiveVersion)
        assertTrue(firstInstall.capabilities.all { it.before == 0 && it.after > 0 })
    }
}
