package io.weave.client.routing
import org.junit.Assert.*
import org.junit.Test
class SignedRuleEvidenceTest {
 private val set=RemoteRuleSet(name="fixture",url="https://private.invalid/rules",behavior=RuleSetBehavior.DOMAIN,
   action=LocalRuleAction.DEFAULT,sha256="a".repeat(64),entryCount=3,signedTrust=SignedRuleTrust("key",8L,999L),
   activeVerifiedVersion=6L,activeVerifiedExpiresAt=123L)
 @Test fun selectedReceiptNeverUsesTheHigherWatermarkExpiry() {
   assertEquals(SignedRuleEvidence(6L,8L,123L),set.signedRuleEvidence())
   assertTrue(requireNotNull(set.signedRuleEvidence()).restoredEarlier)
   assertEquals(SignedRuleEvidence(8L,8L,999L),set.copy(activeVerifiedVersion=8L,activeVerifiedExpiresAt=999L).signedRuleEvidence())
   assertFalse(requireNotNull(set.copy(activeVerifiedVersion=8L,activeVerifiedExpiresAt=999L).signedRuleEvidence()).restoredEarlier)
 }
 @Test fun incompleteReceiptDoesNotInventVersionOrExpiry() {
   for(row in listOf(set.copy(activeVerifiedVersion=null),set.copy(activeVerifiedExpiresAt=null),
     set.copy(activeVerifiedVersion=9L),set.copy(activeVerifiedExpiresAt=0L),set.copy(sha256=null),set.copy(entryCount=0))) {
     assertEquals(SignedRuleEvidence(null,8L,null),row.signedRuleEvidence())
   }
   assertNull(set.copy(signedTrust=null).signedRuleEvidence())
 }
}
