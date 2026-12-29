package io.weave.client.subscription

import io.weave.client.lowerHex
import java.security.MessageDigest
import kotlin.random.Random
import org.junit.Assert.*
import org.junit.Test

class StoredNodeIdDigestRegressionTest {
    private fun reference(fingerprint:String, occurrence:Int)=MessageDigest.getInstance("SHA-256")
        .digest("$fingerprint\u0000$occurrence".toByteArray(Charsets.UTF_8)).lowerHex(8)

    @Test fun preservesAllUtf16UnitBoundariesAndSignedDecimalOccurrences(){
        val digest=MessageDigest.getInstance("SHA-256")
        for(i in 0..65535) {
            val value="p\u0000"+i.toChar()+"\u0000x"
            val occurrence=when(i%6){0->0;1->9;2->10;3->-1;4->Int.MIN_VALUE;else->Int.MAX_VALUE}
            assertEquals(reference(value,occurrence),subscriptionNodeId(digest,value,occurrence))
        }
    }
    @Test fun repeatedUseKeepsDigestAndLegacyNameProtocolIdentityExact(){
        val random=Random(4102);val digest=MessageDigest.getInstance("SHA-256")
        val pieces=listOf("", "x", "中文🚇", "é", "\uD800","\uDC00","\u0000","source","a".repeat(256))
        repeat(4096){
            val fingerprint=List(random.nextInt(0,10)){pieces.random(random)}.joinToString("")
            val occurrence=random.nextInt()
            assertEquals(reference(fingerprint,occurrence),subscriptionNodeId(digest,fingerprint,occurrence))
        }
        // A supplied digest may already contain bytes; preserve its normal finalization/reset semantics.
        val prefix="prefix".toByteArray()
        val old=MessageDigest.getInstance("SHA-256");old.update(prefix);digest.update(prefix)
        assertEquals(old.digest("vless\u0000Desk\u00000".toByteArray()).lowerHex(8),subscriptionNodeId(digest,"vless\u0000Desk",0))
        assertEquals(reference("vless\u0000Desk",0),subscriptionNodeId(digest,"vless\u0000Desk",0))
    }
}
