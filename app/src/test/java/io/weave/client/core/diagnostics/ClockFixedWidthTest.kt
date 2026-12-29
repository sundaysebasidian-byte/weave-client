package io.weave.client.core.diagnostics
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.time.format.ResolverStyle
import java.util.Locale
import kotlin.random.Random
import org.junit.Test
import org.junit.Assert.*
class ClockFixedWidthTest {
 @Test fun exhaustiveValidAndMalformedAsciiUnicodeGrammar(){
  val fmt=DateTimeFormatter.ofPattern("HH:mm:ss",Locale.ROOT).withResolverStyle(ResolverStyle.STRICT)
  repeat(86400){ val t=LocalTime.ofSecondOfDay(it.toLong()); assertEquals(t,coreLogTime(fmt.format(t))) }
  val r=Random(205);val chars="0123456789: +-０１２３４５６７８９١٢٣٤٥٦٧٨٩\u0000"
  val controls=listOf("24:00:00","12:60:00","23:59:60","00:00:00","02:00:01Z","١٢:٠٠:٠٠","１２:００:００","-1:00:00","00:00:00\n","")
  for(s in controls+List(50000){buildString{repeat(r.nextInt(5,12)){append(chars[r.nextInt(chars.length)])}}}){
   val expected=if(s.length!=8)null else runCatching{LocalTime.parse(s,fmt)}.getOrNull()
   assertEquals(s,expected,coreLogTime(s))
  }
 }
}
