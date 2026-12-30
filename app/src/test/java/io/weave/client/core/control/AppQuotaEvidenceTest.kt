package io.weave.client.core.control
import java.time.LocalDate
import org.junit.Assert.*
import org.junit.Test
class AppQuotaEvidenceTest {
 private val day=LocalDate.of(2027,3,31)
 private val app=AppControl("fixture",limitBytes=100,period=LimitPeriod.DAY)
 @Test fun usageNeedsOwnUidRealCounterAndCurrentCalendarPeriod() {
   val ledger=AppControlLedger(mapOf(app.packageName to SavedUsage(app.period.key(day),20,0)))
   assertFalse(ledger.hasCurrentUsage(app,10001,day))
   ledger.observe(mapOf(app to 10001),emptyMap(),day)
   assertFalse(ledger.hasCurrentUsage(app,10001,day))
   ledger.observe(mapOf(app to 10001),mapOf(10001 to 0L),day)
   assertTrue(ledger.hasCurrentUsage(app,10001,day))
   assertFalse(ledger.hasCurrentUsage(app,10002,day))
   assertFalse(ledger.hasCurrentUsage(app,10001,day.plusDays(1)))
   assertFalse(ledger.hasCurrentUsage(app.copy(limitBytes=0),10001,day))
   ledger.observe(mapOf(app to 10002),emptyMap(),day)
   assertFalse(ledger.hasCurrentUsage(app,10002,day))
   ledger.observe(mapOf(app to 10002),mapOf(10002 to 9L),day)
   assertTrue(ledger.hasCurrentUsage(app,10002,day))
 }
 @Test fun aKnownZeroIsNotMissingAndRemainingSaturatesAtZero() {
   assertEquals(100L,remainingControlQuota(0,100,true))
   assertEquals(73L,remainingControlQuota(27,100,true))
   assertEquals(0L,remainingControlQuota(100,100,true))
   assertEquals(0L,remainingControlQuota(Long.MAX_VALUE,100,true))
   for(v in listOf(null,-1L,0L,27L))assertNull(remainingControlQuota(v,100,false))
   assertNull(remainingControlQuota(-1,100,true))
   assertNull(remainingControlQuota(0,0,true))
 }
}
