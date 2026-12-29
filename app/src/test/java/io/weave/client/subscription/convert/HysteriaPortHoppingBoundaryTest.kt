package io.weave.client.subscription.convert
import org.junit.Assert.*
import org.junit.Test

class HysteriaPortHoppingBoundaryTest {
    private fun link(scheme:String,authority:String,query:String="")="$scheme://fixture@edge.example$authority$query#test"
    private fun read(scheme:String,authority:String,query:String="")=ShareLinkReader.read(link(scheme,authority,query)).nodes.single()
    @Test fun malformedHoppingCanNeverFallBackToTheFirstPort() {
        for(scheme in listOf("hysteria","hysteria2")) for(range in listOf("443,broken","443,","443-","443,1-","443,00000","443,65536","443,900-800","443,١٢")) {
            val e=assertThrows("$scheme $range",NodeRejected::class.java){read(scheme,":$range")}
            assertEquals(SkipReason.INCOMPLETE,e.reason)
        }
    }
    @Test fun invalidSeparateHoppingCannotBecomeAnOrdinaryEndpoint() {
        for(range in listOf("broken","2000-","2000,65536","2000-1000","0","1,,2")) {
            assertEquals(SkipReason.INCOMPLETE,assertThrows(NodeRejected::class.java){read("hysteria2",":443","?mport=$range")}.reason)
        }
    }
    @Test fun validDefaultSingleRangesAndLeadingZerosPreserveExactOutput() {
        for(scheme in listOf("hysteria","hysteria2")) {
            assertEquals(443,read(scheme,"")["port"])
            assertEquals(8443,read(scheme,":8443")["port"])
            val range=read(scheme,":00443,20000-50000,65535")
            assertEquals(443,range["port"]);assertEquals("00443,20000-50000,65535",range["ports"])
            val separate=read(scheme,":8443","?mport=20000-50000")
            assertEquals(8443,separate["port"]);assertEquals("20000-50000",separate["ports"])
            assertEquals("443-6000",read(scheme,":443-6000","?mport=1234")["ports"])
        }
    }
    @Test fun validSiblingStillImportsAndMalformedRangeIsRecorded() {
        val result=ShareLinkReader.read(link("hysteria2",":443,broken")+10.toChar()+link("hysteria2",":9443"))
        assertEquals(listOf(9443),result.nodes.map{it["port"]})
        assertEquals(listOf(SkipReason.INCOMPLETE),result.skipped.map{it.reason})
    }
}
