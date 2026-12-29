package io.weave.client.policy
import org.junit.Assert.*
import org.junit.Test
class PolicyCidrCompilerBoundaryTest {
 private fun pack(type:PolicyRuleType,value:String,active:Boolean=true)=PolicyPack("fixture","fixture",1,"","local",
  listOf(PolicyRule(type,value,PolicyRuleAction.REJECT)),"",PolicyPackIntegrity.UNSIGNED_REVIEW,active=active)
 @Test fun malformedNumericPrefixesNeverReachCoreCompiler(){
  for(type in listOf(PolicyRuleType.IP_CIDR,PolicyRuleType.IP_CIDR6)){
   for(bad in listOf("999.0.0.1/24","192.0.2.1/33","192.0.02.1/24","2001:db8::/129","2001:::1/64","deadbeef/24","192.0.2.1/024","192.0.2.1/24/24")){
    assertThrows("type=$type value=$bad",IllegalArgumentException::class.java){PolicyPackCompiler.compile(listOf(pack(type,bad)))}
    assertEquals(emptyList<String>(),PolicyPackCompiler.compile(listOf(pack(type,bad,false))))
   }
  }
 }
 @Test fun exactBothMihomoAliasesAndHostBitsPreserved(){
  for(type in listOf(PolicyRuleType.IP_CIDR,PolicyRuleType.IP_CIDR6)){
   for(good in listOf("192.0.2.7/24","0.0.0.0/0","255.255.255.255/32","2001:DB8::1/64","::/0","::ffff:192.0.2.128/128")){
    assertEquals(listOf("${type.name.replace('_','-')},$good,REJECT"),PolicyPackCompiler.compile(listOf(pack(type,good))))
   }
  }
 }
}
