package io.weave.client.core.engine
import org.junit.Test
import org.junit.Assert.*
class DuplicateFingerprintScratchTest {
 @Test fun largeAndNonLatinNestedKeysNeverContaminateFollowingRowsOrChangeFirstOwner() {
  val a=mapOf("name" to "first","server" to "edge","nested" to mapOf("X" to "你".repeat(10000),"list" to listOf(":",null,443)))
  val b=mapOf("name" to "second","server" to "edge","nested" to listOf("x",443))
  val c=mapOf("name" to "third","server" to "edge","nested" to listOf("x","443"))
  val other=mapOf("name" to "fourth","server" to "other","nested" to listOf("x",443))
  val x=NodeDuplicates.find(listOf("old" to listOf(a,b,b),"new" to listOf(c,other,a+("name" to "large"))))
  assertEquals(listOf(listOf("old","second","new","third"),listOf("old","first","new","large")),
   x.map{listOf(it.keptSubscription,it.keptName,it.subscription,it.name)})
 }
}
