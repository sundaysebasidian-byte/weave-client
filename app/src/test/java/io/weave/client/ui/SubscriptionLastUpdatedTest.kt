package io.weave.client.ui
import org.junit.Assert.*
import org.junit.Test
import java.text.DateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
class SubscriptionLastUpdatedTest {
 @Test fun unknownInvalidAndClockRollbackDoNotPretendFreshness() {
  for (at in listOf(null,0L,-1L,1001L,Long.MAX_VALUE)) assertNull(subscriptionLastUpdatedText(at,1000,"en-US",TimeZone.getTimeZone("UTC")))
 }
 @Test fun exactDateTimeRespectsActiveLanguageAndZone() {
  val at=1_700_000_000_000L
  for (tag in listOf("en-US","zh-CN","zh-TW","ja-JP","ar","de","es","fr","hi","ko","ru")) for(zone in listOf("UTC","Asia/Shanghai","America/New_York")){
   val tz=TimeZone.getTimeZone(zone)
   val expected=DateFormat.getDateTimeInstance(DateFormat.MEDIUM,DateFormat.SHORT,Locale.forLanguageTag(tag)).apply { timeZone=tz }.format(Date(at))
   assertEquals(expected,subscriptionLastUpdatedText(at,at+1,tag,tz))
  }
  assertNotEquals(subscriptionLastUpdatedText(at,at,"en-US",TimeZone.getTimeZone("UTC")),subscriptionLastUpdatedText(at,at,"en-US",TimeZone.getTimeZone("Asia/Shanghai")))
 }
}
