package io.weave.client.routing
import io.weave.client.domain.RouteKind
import io.weave.client.domain.RouteTarget
import org.junit.Assert.*
import org.junit.Test
class ServiceConflictTallyTest {
 private val a=RouteTarget(RouteKind.FIXED,"label-a", "s","a")
 private val b=RouteTarget(RouteKind.FIXED,"label-b", "s","b")
 private fun catalog(domains:Map<ServiceCategory,List<String>>) = ServiceCatalog.of("2027-01-02",
  ServiceCategory.entries.associateWith { domains[it]?:listOf("${it.id}.fixture.example") },
  ServiceCategory.entries.associateWith { listOf("192.0.2.0/24") })
 @Test fun firstEarlierWinnerEvenWhenSameExitAndLocalRuleWins() {
   val catalog=catalog(mapOf(ServiceCategory.AI to listOf("+.base.example"),ServiceCategory.MESSAGING to listOf("+.base.example"),
      ServiceCategory.STREAMING to listOf("one.base.example","two.base.example","local.example")))
   val exits=mapOf(ServiceCategory.AI to a,ServiceCategory.MESSAGING to b,ServiceCategory.STREAMING to a.copy(label="different"))
   val rule=LocalRouteRule(type=LocalRuleType.DOMAIN,value="local.example",action=LocalRuleAction.DIRECT)
   val rows=ServiceConflicts.find(exits,catalog,listOf(rule))
   assertEquals(listOf(ServiceCategory.MESSAGING,ServiceCategory.STREAMING),rows.map{it.category})
   assertEquals(ServiceCategory.AI,rows[0].winner)
   assertNull(rows[1].winner)
   assertEquals("local.example",rows[1].example)
 }
 @Test fun preservesFirstExampleAndCountInsertionOrder() {
   val lists=catalog(mapOf(ServiceCategory.AI to listOf("+.common.example"),ServiceCategory.MESSAGING to listOf("+.msg.example"),
      ServiceCategory.DEVELOPMENT to listOf("b.msg.example","b.common.example","a.msg.example","a.common.example","own.example")))
   val exits=mapOf(ServiceCategory.AI to a,ServiceCategory.MESSAGING to a,ServiceCategory.DEVELOPMENT to b)
   val rows=ServiceConflicts.find(exits,lists,emptyList())
   assertEquals(listOf(ServiceCategory.MESSAGING,ServiceCategory.AI),rows.map{it.winner})
   assertEquals(listOf("b.msg.example","b.common.example"),rows.map{it.example})
   assertEquals(listOf(2,2),rows.map{it.count})
 }
}
