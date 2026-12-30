package io.weave.client.core.diagnostics
import io.weave.client.core.diagnostics.LinkTimeline.Transport.*
import io.weave.client.core.diagnostics.LinkTimeline.Validation.*
import org.junit.Assert.*
import org.junit.Test
class LinkObservedChangesTest {
 @Test fun countsOnlyAdjacentKnownTransfersAndTheNextRecordedValidation() {
   val j=LinkTimeline().apply{
     observe(1,WIFI,YES);observe(1,CELLULAR,NO);observe(2,CELLULAR,YES);observe(9,WIFI,UNKNOWN)
     observe(10,VPN_ONLY,UNKNOWN);observe(11,CELLULAR,YES);observe(12,NO_DEFAULT,UNKNOWN);observe(13,WIFI,YES)
     observe(14,MULTIPLE,UNKNOWN);observe(15,CELLULAR,YES);observe(16,WIFI,YES);observe(17,CELLULAR,UNKNOWN)
   }
   val result=linkObservedChanges(LinkTimeline.decode(j.encode()).entries())
   assertEquals(ObservedLinkChangeCount(0,1,1),result.wifiToMobile)
   assertEquals(ObservedLinkChangeCount(1,0,1),result.mobileToWifi)
 }
 @Test fun noFirstOrSameTransportInventedAndClockRegressionNeverCounts() {
   val first=LinkTimeline().apply{observe(10,WIFI,YES)}.entries().single()
   val older=LinkTimeline().apply{observe(8,CELLULAR,YES)}.entries().single()
   val same=LinkTimeline().apply{observe(11,WIFI,NO)}.entries().single()
   assertEquals(ObservedLinkChanges(),linkObservedChanges(emptyList()))
   assertEquals(ObservedLinkChanges(),linkObservedChanges(listOf(first)))
   assertEquals(ObservedLinkChanges(),linkObservedChanges(listOf(first,same)))
   assertEquals(ObservedLinkChanges(),linkObservedChanges(listOf(first,older)))
 }
}
