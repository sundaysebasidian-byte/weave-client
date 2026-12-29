package io.weave.client.routing
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test
import kotlin.random.Random
class RuleRevisionStreamTest {
 @Test fun exactLegacyFingerprintForUnicodeNullsDuplicateIdsAndUnknownRules() {
  val r=Random(203)
  val weird=listOf("", "\u0000", "\n", "测试abc", "\ud800", "\udc00", "𐒡", "x\u0000y", "line\nbreak", "x\ud800y", "🍥")
  repeat(1200){i->
   val n=if(i%25==0)256 else r.nextInt(0,60)
   val rules=List(n){j->LocalRouteRule(if(j%5==0)"same" else weird[r.nextInt(weird.size)]+j,LocalRuleType.entries[r.nextInt(7)],weird[r.nextInt(weird.size)]+j,LocalRuleAction.entries[r.nextInt(3)],r.nextBoolean(),if(r.nextBoolean()) null else weird[r.nextInt(weird.size)])}
   val legacy=RuleSetParser.sha256(rules.filter{it.enabled}.map{listOf(it.id,it.type.name,it.value,it.action.name,it.groupId.orEmpty()).joinToString("\u0000")})
   assertEquals(legacy, LocalRuleCompiler.revision(rules))
  }
  val a=LocalRouteRule("a",LocalRuleType.DOMAIN,"a.example.test",LocalRuleAction.REJECT)
  val b=a.copy(id="b",value="b.example.test")
  assertEquals(LocalRuleCompiler.revision(listOf(a)),LocalRuleCompiler.revision(listOf(a,b.copy(enabled=false))))
  assertNotEquals(LocalRuleCompiler.revision(listOf(a,b)),LocalRuleCompiler.revision(listOf(b,a)))
 }
}
