package io.weave.client.ui

import io.weave.client.benchmark.B198HostPairs
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Test

class ConnectionTrafficLabelB198PerfTest {
    private fun pair(up:String,down:String) = "\u2066↑\u00a0"+up.replace(' ','\u00a0')+
        "\u2069 · \u2066↓\u00a0"+down.replace(' ','\u00a0')+"\u2069"
    @Test fun actualPriorAndCurrentDisplayLabelSameUtf16AndWork() {
        val host=B198HostPairs()
        val normal=listOf("0 B/s","1 B/s","80 B/s","1023 B/s","1.0 KB/s","3.2 MB/s","128 MB/s","1.7 GB/s","8 PB/s")
        val mixed=listOf("","0 B","  ","A B C","\u00a0","\u2066\u2069","नमस्ते","مرحبا","🙂","\ud801","\udc00","a\t b","\u0000","中文","12\u202fB/s")
        val rng=Random(198)
        fun verify(a:String,b:String) {
            val expected=pair(a,b)
            assertEquals(expected,PriorB198ConnectionTrafficLabel.format(a,b))
            assertEquals(expected,ConnectionTrafficLabel.format(a,b))
        }
        for(a in mixed)for(b in mixed)verify(a,b)
        repeat(20000){
            val a=List(rng.nextInt(96)){if(rng.nextInt(4)==0)' 'else rng.nextInt(65536).toChar()}.joinToString("")
            val b=List(rng.nextInt(96)){if(rng.nextInt(4)==0)' 'else rng.nextInt(65536).toChar()}.joinToString("")
            verify(a,b)
        }
        for((label,n,terms) in listOf(Triple("typical-single",1,normal),Triple("typical-48",48,normal),
            Triple("typical-256",256,normal),Triple("unicode-mixed-48",48,mixed))) {
            val pairs=List(n){terms[it%terms.size] to terms[(7*it+1)%terms.size]}
            val repeats=when(n){1->4096;48->128;else->24}
            fun work(prior:Boolean):List<String>{
                var result=emptyList<String>()
                repeat(repeats){result=pairs.map{(a,b)->if(prior)PriorB198ConnectionTrafficLabel.format(a,b) else ConnectionTrafficLabel.format(a,b)}}
                return result
            }
            host.run("rtl-label-$label",{work(true)},{work(false)})
        }
    }
}
