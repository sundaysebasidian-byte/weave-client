package io.weave.client.subscription.convert
import org.junit.Assert.*
import org.junit.Test
class XhttpFieldRangeTest {
 private fun project(value:Any?):Map<String,Any?> = XhttpOptions.read(mapOf("xPaddingBytes" to value),ProxyNode("sample",CoreProtocol.VLESS))
 @Test fun exactLooseScalarContract(){
   val cases=listOf(null to null, "" to null, " \u00a0" to null, " 1-10 " to " 1-10 ", 7 to "7", 7L to "7", true to "true", 7.0 to "7", 7.5 to "7.5", Double.NaN to "NaN", -0.0 to "0", 1e15 to "1.0E15", 7f to null, 7.toShort() to null, listOf(1) to null)
   for((v,expected) in cases) assertEquals("value=$v",expected,project(v)["x-padding-bytes"])
 }
 @Test fun rangeMapAndNestedReuseRetainExactFields(){
   assertEquals("1-3",project(mapOf("from" to 1,"to" to 3))["x-padding-bytes"])
   assertTrue(project(mapOf("from" to 1)).isEmpty())
   assertEquals(mapOf("mode" to "packet-up","reuse-settings" to mapOf("max-concurrency" to "2-3","h-keep-alive-period" to 10)),XhttpOptions.read(mapOf("mode" to "packet-up","xmux" to mapOf("maxConcurrency" to mapOf("from" to 2,"to" to 3),"hKeepAlivePeriod" to 10)),ProxyNode("sample",CoreProtocol.VLESS)))
 }
}
