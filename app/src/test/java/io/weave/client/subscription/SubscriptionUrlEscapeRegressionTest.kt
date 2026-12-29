package io.weave.client.subscription

import java.util.Locale
import kotlin.random.Random
import org.junit.Assert.*
import org.junit.Test

class SubscriptionUrlEscapeRegressionTest {
    private val unescaped=listOf(' ','"','<','>','\\','^',96.toChar(),'{','|','}')
    private fun expected(raw:String,locale:Locale=Locale.ROOT):String =
        raw.trim().map { if(it in unescaped) "%"+String.format(locale,"%02X",it.code) else it.toString() }.joinToString("")

    @Test fun allUtf16UnitsAndLocaleUppercaseRemainExact(){
        for(i in 0..65535) {
            val raw="x"+i.toChar()+"y"
            assertEquals(expected(raw),escapedSubscriptionUrl(raw))
        }
        val raw="x"+unescaped.joinToString("")+"y"
        for(tag in listOf("en-US","tr-TR","ar-SA","fa-IR","ja-JP","zh-CN","fr-FR","hi-IN")){
            assertEquals(expected(raw,Locale.forLanguageTag(tag)),escapedSubscriptionUrl(raw))
        }
    }
    @Test fun existingEscapedBytesTrimUnicodeAndConverterOrderAreNotRewritten(){
        val raw=" \u2003https://converter.example/sub?url=https://a.example/a|https://b.example/空 格?x=%7c&keep={x}# label \u00a0"
        val escaped=expected(raw)
        assertEquals(escaped,escapedSubscriptionUrl(raw))
        assertEquals(escaped.substringBefore('#'),SubscriptionUrlPolicy().validate(raw).toString())
        val r=Random(8102);val units=listOf("", "🌧", "\uD800","\uDC00","\u00a0","%7C","%20","a", "a b","a|b","中文","\n","\\","{}")
        repeat(6000){
            val value=List(r.nextInt(0,20)){units.random(r)}.joinToString("")
            assertEquals(expected(value),escapedSubscriptionUrl(value))
        }
    }
    @Test fun lengthTrustAndReferencePoliciesStillUseOriginalRawBytes(){
        val policy=SubscriptionUrlPolicy()
        val prefix="https://converter.example/?url="
        val exact=prefix+"x".repeat(8192-prefix.length-1)+"|"
        assertEquals(exact.dropLast(1)+"%7C",policy.validate(exact).toString())
        assertThrows(SubscriptionImportException::class.java){policy.validate(exact+"x")}
        assertThrows(SubscriptionImportException::class.java){policy.validate("http://converter.example/a|b")}
        assertThrows(SubscriptionImportException::class.java){policy.validate("https://user:pass@converter.example/a|b")}
        val base=java.net.URI("https://converter.example/path/file?old=1")
        assertEquals("https://converter.example/path/file?url=a%7Cb",base.resolveSubscriptionReference("?url=a%7Cb").toString())
    }
}
