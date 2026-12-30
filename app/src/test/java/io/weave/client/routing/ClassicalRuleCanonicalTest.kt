package io.weave.client.routing
import org.junit.Assert.*
import org.junit.Test
class ClassicalRuleCanonicalTest {
 @Test fun allCanonicalTypesKeepExactContentAndSpacingFallback() {
  val rows=listOf("DOMAIN,example.org","DOMAIN-SUFFIX,foo.example","DOMAIN-KEYWORD,token","IP-CIDR,10.0.0.0/8,no-resolve","IP-CIDR6,2001:db8::/32","DST-PORT,0-65535","PROCESS-NAME,foo.exe","GEOSITE,cn","GEOIP,CN,no-resolve","IP-ASN,4294967295")
  assertEquals(rows,RuleSetParser.parse(rows.joinToString("\n"),RuleSetBehavior.CLASSICAL))
  assertEquals(rows,RuleSetParser.parse(rows.joinToString("\r\n"){ it.replaceFirst(","," , ").replace(",no-resolve",", no-resolve").replaceBefore(",",it.substringBefore(",").lowercase()+" ") },RuleSetBehavior.CLASSICAL))
 }
 @Test fun aliasesAndMalformedOptionsStillFollowExactOldValidation() {
  val good="domain,Example.org\nIP-ASN,0,no-resolve\nGEOſITE,cn"
  assertEquals(listOf("DOMAIN,Example.org","IP-ASN,0,no-resolve","GEOSITE,cn"),RuleSetParser.parse(good,RuleSetBehavior.CLASSICAL))
  for (v in listOf("DOMAIN,example.org,DIRECT","IP-ASN,0001","IP-CIDR,1.2.3.4/24,no-resolve,","GEOIP,CN,NO-RESOLVE","DOMAIN,example.org,","DOMAIN-SUFFIX,.example.org")) assertTrue(runCatching { RuleSetParser.parse(v,RuleSetBehavior.CLASSICAL) }.exceptionOrNull() is RuleSetException)
 }
}
