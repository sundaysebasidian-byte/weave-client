package io.weave.client.ui
import io.weave.client.routing.*
import org.junit.Assert.*
import org.junit.Test
import java.util.UUID

class HostsBatchReuseRegressionTest {
    @Test fun largeHostsPreviewPreservesBlockedDomainsInvalidMappingsAndOrder() {
        val input=buildString {
            appendLine("# local synthetic host list")
            repeat(256){i->appendLine("${listOf("0.0.0.0","127.0.0.1","::","::1")[i%4]}${if(i%2==0)"\t"else"  "}MiXeD-$i.Example.invalid # note")}
            appendLine("192.0.2.1 disallowed.example.invalid")
            appendLine("0.0.0.0 mixed-33.example.invalid")
        }
        val result=parseRuleBatch(input,emptyList(),RulePage.HOSTS)
        assertEquals((0 until 256).map{"mixed-$it.example.invalid"},result.rows.map{it.value})
        assertEquals(listOf(258),result.invalid);assertEquals(1,result.duplicates)
        assertTrue(result.rows.all{it.type==LocalRuleType.DOMAIN&&it.action==LocalRuleAction.REJECT&&it.enabled&&it.groupId==null})
        assertEquals(result.rows.size,result.rows.map{it.id}.distinct().size)
        assertTrue(result.rows.all{UUID.fromString(it.id).version()==4})
    }
    @Test fun whitespaceAndSingleDomainKeepExactLegacyAdmission() {
        val input="solo.example.invalid\n0.0.0.0\tOne.Example.invalid\tTwo.example.invalid\n::\u00A0nope.example.invalid\n127.0.0.1 invalid\n0.0.0.0 solo.example.invalid"
        val result=parseRuleBatch(input,emptyList(),RulePage.HOSTS)
        assertEquals(listOf("solo.example.invalid","one.example.invalid","two.example.invalid"),result.rows.map{it.value})
        assertEquals(listOf(3,4),result.invalid);assertEquals(1,result.duplicates)
    }
}
