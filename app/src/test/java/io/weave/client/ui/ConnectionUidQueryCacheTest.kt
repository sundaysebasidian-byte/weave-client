package io.weave.client.ui

import io.weave.client.core.diagnostics.CoreConnection
import java.time.Instant
import org.junit.Assert.*
import org.junit.Test

class ConnectionUidQueryCacheTest {
    private fun row(id:String,uid:Int,process:String="",at:String="2025-01-01T00:00:00Z")=
        CoreConnection(id,uid,process,"tcp","","",emptyList(),0L,0L,at)
    @Test fun staleLabelFallbackMatchesAllBmpCharactersExactlyLikeVisibleUid() {
        val rows=listOf(row("signed",Int.MIN_VALUE),row("positive",10031),row("zero",0))
        val names=rows.associate { it.uid to ConnectionLabel("invalid older installation",Instant.parse("2026-01-01T00:00:00Z")) }
        for (code in 0..65535) {
            val q=code.toChar().toString()
            val expected=rows.filter { ("UID ${it.uid}").contains(q.trim(),ignoreCase=true) }
            val actual=filterConnectionRows(rows,q,names)
            assertEquals("BMP code $code",expected,actual)
        }
    }
    @Test fun directMappedCollisionsNeverConfuseDifferentSignedUidOrNewQueries() {
        val keys=listOf(1,65,-63,Int.MIN_VALUE+1,10001,10065,0,Int.MIN_VALUE,Int.MAX_VALUE)
        val rows=List(800){row("r-$it",keys[it%keys.size])}
        val stale=rows.associate { it.uid to ConnectionLabel("stale",Instant.parse("2026-01-01T00:00:00Z")) }
        for(q in listOf("UID 65","uid 1","-63","uıd","uİ","UID 0","-2147483648","Ｕ","🗼","\uD800","\uDC00","no match")) {
            val expected=rows.filter { ("UID ${it.uid}").contains(q.trim(),ignoreCase=true) }
            val a=filterConnectionRows(rows,q,emptyMap());val b=filterConnectionRows(rows,q,stale)
            assertEquals(q,expected,a);assertEquals(q,expected,b)
            expected.indices.forEach { i -> assertSame(expected[i],a[i]);assertSame(expected[i],b[i]) }
        }
        val names=mapOf(65 to ConnectionLabel("Reader",Instant.EPOCH))
        assertEquals(rows.filter{it.uid==65},filterConnectionRows(rows,"Reader",names))
        assertEquals(rows.filter{it.uid!=65&&("UID ${it.uid}").contains("UID 65",true)},filterConnectionRows(rows,"UID 65",names))
    }
    @Test fun staleLabelNonUidProcessAliasCanStillMatchAndUnknownFlagWins() {
        val rows=List(300){i->row("r-$i",if(i%3==0)-1 else 10031,if(i%2==0)"reader.worker" else "")}
        val stale=rows.associate{it.uid to ConnectionLabel("not current",Instant.parse("2026-01-01T00:00:00Z"))}
        assertEquals(rows.filter{it.process.isNotEmpty()},filterConnectionRows(rows,"reader",stale))
        assertEquals(rows.filter{it.uid<=0||it.process.isNotEmpty()},filterConnectionRows(rows,"reader",stale,true))
        assertSame(rows,filterConnectionRows(rows,"  ",stale))
    }
    @Test fun largeUidCacheDoesNotChangeCancellationOrInputReads() {
        var reads=0;var checks=0
        val rows=object:AbstractList<CoreConnection>(){
            override val size=500
            override fun get(index:Int):CoreConnection{reads++;return row("r-$index",index%32)}
        }
        val stop=IllegalStateException("fixture stop")
        assertSame(stop,assertThrows(IllegalStateException::class.java){
            filterConnectionRows(rows,"UID",emptyMap()){if(++checks==2)throw stop}
        })
        assertEquals(129,reads)
    }
}
