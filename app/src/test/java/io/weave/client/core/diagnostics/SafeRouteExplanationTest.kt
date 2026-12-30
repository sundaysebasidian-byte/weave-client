package io.weave.client.core.diagnostics
import io.weave.client.domain.RouteKind
import org.junit.Assert.*
import org.junit.Test
class SafeRouteExplanationTest {
 @Test fun typedDecisionAndMissingExitNeverPretendLiveVerification() {
  for(source in RouteDecisionSource.entries)for(target in RouteKind.entries+null) {
   val text=safeRouteExplanation(source,target,listOf(LensState.VERIFIED,LensState.NOT_TESTED,LensState.VERIFIED,LensState.UNKNOWN))
   assertTrue(text.contains("scope=LOCAL_SIMULATION\n"))
   assertTrue(text.contains("decision=${source.name}\n"))
   assertTrue(text.contains("target=${target?.name?:"NO_EXIT"}\n"))
   assertTrue(text.contains("checks.VERIFIED=2\n"))
   assertTrue(text.contains("checks.ATTENTION=0\n"))
   assertTrue(text.endsWith("Not a live network test."))
  }
 }
 @Test fun emptyChecksAreExplicitZeroEvidence() {
  val result=safeRouteExplanation(RouteDecisionSource.UNKNOWN,null,emptyList())
  for(state in LensState.entries)assertTrue(result.contains("checks.${state.name}=0\n"))
  assertTrue(result.contains("target=NO_EXIT"))
 }
}
