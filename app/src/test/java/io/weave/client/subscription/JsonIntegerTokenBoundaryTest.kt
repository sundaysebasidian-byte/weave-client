package io.weave.client.subscription
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
class JsonIntegerTokenBoundaryTest {
 private fun expected(token:String):Number? = if ('.' in token || 'e' in token || 'E' in token) token.toDoubleOrNull()?.takeIf {it.isFinite()} else token.toLongOrNull() ?: token.toDoubleOrNull()?.takeIf {it.isFinite()}
 private fun checkToken(token:String) {
  val ref=expected(token)
  if(ref==null){assertThrows(SubscriptionImportException::class.java){BoundedJsonReader.parseObject("{\"num\":$token}")};return}
  val actual=BoundedJsonReader.parseObject("{\"num\":$token}")["num"]
  if(ref is Long){assertEquals(token,ref,actual)} else {assertEquals(token,ref.toDouble().toRawBits(),(actual as Double).toRawBits())}
 }
 @Test fun exactSignedLongAndOverflowBoundaries() {
  listOf("0","-0","1","-1","9223372036854775807","9223372036854775808","-9223372036854775808","-9223372036854775809","18446744073709551616","-18446744073709551616","-0.0","-0e1","1e-300","1e309","-1e309","1.0000000000000000000001","9".repeat(309)).forEach(::checkToken)
  for (bad in listOf("01","-01","+1","1.","1e","1e+","--1",".1","0x10","NaN","Infinity")) assertThrows(SubscriptionImportException::class.java){BoundedJsonReader.parseObject("{\"num\":$bad}")}
 }
 @Test fun randomizedExactIntegerAndDoubleTypeBits() {
  val r=Random(206)
  repeat(6000){i->val token=when(i%5){0->r.nextLong().toString();1->(if(r.nextBoolean())"-" else "")+r.nextInt(1,10)+buildString{repeat(r.nextInt(0,55)){append(r.nextInt(10))}};2->r.nextLong().toString()+".125";3->r.nextLong().toString()+"e"+r.nextInt(-350,350);else->if(r.nextBoolean())"0" else "-0"};checkToken(token)}
 }
}
