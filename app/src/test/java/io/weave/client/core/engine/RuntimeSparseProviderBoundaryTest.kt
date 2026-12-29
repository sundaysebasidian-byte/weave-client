package io.weave.client.core.engine
import io.weave.client.domain.*
import org.junit.Assert.*
import org.junit.Test
class RuntimeSparseProviderBoundaryTest {
 private fun target(k:RouteKind,id:String?=null,g:String?=null)=RouteTarget(k,k.name,id,groupId=g)
 @Test fun sparseAndDenseMembershipPreserveConfiguredOrdering(){
  val ids=listOf("manual","first","second","first","third","fourth","fifth","last")
  val shared=listOf(target(RouteKind.FIXED,"missing"),target(RouteKind.FIXED,"last"),target(RouteKind.FIXED,"manual"))
  val sparse=MihomoRuntimePlanner.plan(emptyList(),RoutingMode.DIRECT,null,ids,sharedTargets=shared,explicitOnlySubscriptionIds=setOf("manual"))
  assertEquals(listOf("last","manual"),sparse.activeSubscriptionIds.toList())
  assertTrue(sparse.automaticSubscriptionIds.isEmpty())
  val dense=MihomoRuntimePlanner.plan(emptyList(),RoutingMode.GLOBAL,null,ids,strategyScope=StrategyScope.CROSS_SUBSCRIPTION,explicitOnlySubscriptionIds=setOf("manual"))
  assertEquals(listOf("first","second","third","fourth","fifth","last"),dense.activeSubscriptionIds.toList())
  assertTrue(dense.usesCrossSubscriptionGroup)
 }
}
