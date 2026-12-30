package io.weave.client.routing
import io.weave.client.domain.RouteKind
import io.weave.client.domain.RouteTarget
import java.util.UUID
import org.junit.Assert.*
import org.junit.Test
class CustomConflictPriorityTest {
 private val direct=RouteTarget(RouteKind.DIRECT,"d")
 private val block=RouteTarget(RouteKind.BLOCK,"b")
 private fun service(id:Int,name:String,entries:List<String>,target:RouteTarget?)=CustomService(UUID(0,id.toLong()).toString(),name,ServiceCategory.AI,entries,target)
 private fun lists()=ServiceCatalog.of("2027-01-02",ServiceCategory.entries.associateWith{listOf("+.example.org")},
     ServiceCategory.entries.associateWith{listOf("198.51.100.0/24","2001:db8::/32")})
 @Test fun localAndBuiltinSameExitStillStopLowerPriorityConflict() {
   val earlier=service(1,"earlier",listOf("example.org","2001:db8::/32"),block)
   val target=service(2,"current",listOf("local.example.org","2001:db8:1::/48"),direct)
   val book=ServiceBook(mapOf(ServiceCategory.AI to direct,ServiceCategory.MESSAGING to direct),listOf(earlier,target))
   val rule=LocalRouteRule(type=LocalRuleType.DOMAIN,value="local.example.org",action=LocalRuleAction.DIRECT)
   assertTrue(book.conflicts(lists(),listOf(rule)).none{it.id==target.id})
 }
 @Test fun earlierControlAndFirstMatchingLocalRuleKeepCountAndExample() {
   val a=service(1,"first",listOf("fixture.example","2001:db9::/32"),block)
   val b=service(2,"second",listOf("b.fixture.example","2001:db9:2::/48"),direct)
   val inactive=service(3,"inactive",listOf("fixture.example"),null)
   val book=ServiceBook(emptyMap(),listOf(a,inactive,b))
   val rows=book.conflicts(lists(),emptyList())
   assertEquals(listOf(CustomConflict(b.id,null,"first",2,"b.fixture.example")),rows)
   val local=LocalRouteRule(type=LocalRuleType.DOMAIN,value="b.fixture.example",action=LocalRuleAction.REJECT)
   assertEquals(listOf(CustomConflict(b.id,null,null,1,"b.fixture.example"),CustomConflict(b.id,null,"first",1,"2001:db9:2::/48")),book.conflicts(lists(),listOf(local)))
 }
}
