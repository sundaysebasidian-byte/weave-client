package io.weave.client.core.diagnostics

import java.time.LocalDate
import kotlin.random.Random
import org.junit.Assert.*
import org.junit.Test

class TrafficCsvAppendTest {
    private fun oracle(value:String):String {
        val clean=value.replace('\r',' ').replace('\n',' ').replace('\t',' ')
        val first=clean.firstOrNull{!it.isWhitespace()&&!it.isISOControl()&&it.category!=CharCategory.FORMAT}
        val neutralize=if(first!=null&&first in "=+-@＝＋－＠")"'"else ""
        return "\""+neutralize+clean.replace("\"","\"\"")+"\""
    }

    @Test fun allBmpPrefixesAndEscapedFieldsRemainExact() {
        for(n in 0..65535) {
            val value=n.toChar().toString()+"=A\"B\r\n\t"
            assertEquals(oracle(value),csvField(value))
        }
        val words=listOf("","=1"," +1","\uFEFF@x"," \t-","＝x","🌧杭州","a\"b\r\n\t","\"quoted\"","\uD800","\uDC00","a\uD800b")
        for(v in words) assertEquals(oracle(v),csvField(v))
    }

    @Test fun exportPreservesWholeTextRowOrderAndCallbackOwnership() {
        val r=Random(2020)
        val words=listOf("x","=x","\uFEFF-1","'","\"","\t","\r\n","🌧","节点","\uD800","\uDC00","\u0000","\u2028","")
        repeat(500){
            val keys=List(r.nextInt(0,80)) { i -> TrafficKey(EvidenceAxis.entries[r.nextInt(3)],"row-$i") }
            val rows=keys.mapIndexed { i,k -> TrafficDay((i%30).toLong()-15,k,TrafficCount(r.nextLong(),r.nextLong(),r.nextLong())) }
            val labels=keys.associate { it.name to buildString{repeat(r.nextInt(0,9)){append(words.random(r))}} }
            val needed=rows.filter{it.key.axis==EvidenceAxis.NODE}.map{it.key.name}
            val seen=mutableListOf<String>()
            val expected=buildString{
                append("\uFEFFdate,dimension,category,upload_bytes,download_bytes,new_connections\r\n")
                for((d,k,c)in rows){
                    append(LocalDate.ofEpochDay(d)).append(',').append(k.axis).append(',')
                        .append(oracle(if(k.axis==EvidenceAxis.NODE)labels.getValue(k.name)else k.name))
                        .append(',').append(c.up).append(',').append(c.down).append(',').append(c.appearances).append("\r\n")
                }
            }
            val actual=trafficCsv(rows){seen+=it;labels.getValue(it)}
            assertEquals(expected,actual);assertArrayEquals(expected.encodeToByteArray(),actual.encodeToByteArray());assertEquals(needed,seen)
        }
    }

    @Test fun failingNodeDisplayCallbackIsNotSwallowedOrReordered() {
        val rows=List(3){TrafficDay(0,TrafficKey(EvidenceAxis.NODE,"$it"),TrafficCount())}
        val seen=mutableListOf<String>();val failure=IllegalStateException("fixture")
        val got=assertThrows(IllegalStateException::class.java){trafficCsv(rows){seen+=it;if(it=="1")throw failure;it}}
        assertSame(failure,got);assertEquals(listOf("0","1"),seen)
    }
}
