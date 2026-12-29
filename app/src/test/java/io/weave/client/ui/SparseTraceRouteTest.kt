package io.weave.client.ui
import io.weave.client.domain.*
import org.junit.Test
import org.junit.Assert.*
class SparseTraceRouteTest {
 @Test fun sparseIndexKeepsLastPackageOwnerAndRouteOrder() {
  fun r(p:String,n:String)=AppRoute(p,n,"R",RouteTarget(RouteKind.DIRECT,n),0)
  val routes=listOf(r("a","first"),r("b","two"),r("a","last"),r("absent","missing"))
  val uids=(0..31).toCollection(linkedSetOf())
  val calls=mutableListOf<Int>()
  val got=indexConnectionTraceRoutes(routes,uids){i->
   calls+=i
   when(i){1,18->arrayOf("a","other.$i");2->arrayOf("b");else->null}
  }
  assertEquals(uids.toList(),calls)
  assertEquals(listOf(18,2),got.keys.toList())
  assertSame(routes[2],got[18])
  assertSame(routes[1],got[2])
 }
}
