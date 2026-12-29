package io.weave.client.subscription
import org.junit.Assert.*
import org.junit.Test

class IndexReceiptContentTest {
    @Test fun changedMiddleCiphertextNeverSharesTheVerifiedReceipt() {
        val valid="nonce-"+"a".repeat(9000)+"-tag"
        val receipt=IndexReceipt.of(valid,42)
        for(at in listOf(64,65,2047,2048,4095,4096,6143,8191,valid.length-65)) {
            val corrupt=valid.substring(0,at)+"B"+valid.substring(at+1)
            assertEquals(valid.length,corrupt.length)
            assertEquals(valid.take(64),corrupt.take(64))
            assertEquals(valid.takeLast(64),corrupt.takeLast(64))
            assertNotEquals("changed char at $at",receipt,IndexReceipt.of(corrupt,42))
        }
    }

    @Test fun allInteriorUtf16UnitsIncludingMalformedSurrogatesRemainDistinct() {
        val head="A".repeat(64)
        val tail="B".repeat(64)
        for(n in listOf(0,1,2047,2048,2049,4096)) {
            val base=head+"x".repeat(n)
            val cases=listOf("\u0000","\uD800","\uD801","\uDC00","\uDC01","\uFFFD","\u003F","\u00FF","\uFFFF")
            val receipts=cases.map{IndexReceipt.of(base+it+tail,2)}
            assertEquals(cases.size,receipts.distinct().size)
            assertEquals(receipts[1],IndexReceipt.of(String((base+cases[1]+tail).toCharArray()),2))
        }
    }

    @Test fun emptyTinyExactContentAndNodeCountKeepLegacyIdentity() {
        for(v in listOf("","a","tag","a".repeat(128),"a".repeat(2048))) {
            assertEquals(IndexReceipt.of(v,0),IndexReceipt.of(String(v.toCharArray()),0))
            assertNotEquals(IndexReceipt.of(v,0),IndexReceipt.of(v,1))
        }
    }
}
