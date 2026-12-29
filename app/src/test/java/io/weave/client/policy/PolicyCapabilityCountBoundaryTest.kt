package io.weave.client.policy
import org.junit.Assert.*
import org.junit.Test
class PolicyCapabilityCountBoundaryTest {
 private fun pack(v:Int,rules:List<PolicyRule>)=PolicyPack("fixture","fixture",v,"","local",rules,"",PolicyPackIntegrity.UNSIGNED_REVIEW)
 @Test fun distinctDeclarationsAndStableEnumOrder(){
  val all=PolicyRuleType.entries.flatMap{t->PolicyRuleAction.entries.map{a->PolicyRule(t,"fixture",a)}}
  val before=all.reversed()+all
  val after=all.drop(1)+all.last().copy(value="other")+all.last()
  val c=PolicyModuleReview(pack(1,before),pack(2,after),"epoch").capabilities
  assertEquals(all.map{it.type to it.action},c.map{it.type to it.action})
  assertTrue(c.all{it.before==1})
  assertEquals(0,c.first().after);assertEquals(2,c.last().after)
  assertTrue(c.drop(1).dropLast(1).all{it.after==1})
  assertEquals(after.distinct().size,PolicyModuleReview(null,pack(1,after),"").capabilities.sumOf{it.after})
 }
}
