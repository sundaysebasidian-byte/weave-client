package io.weave.client.core.diagnostics

import java.util.Locale
import kotlin.random.Random
import org.junit.Assert.*
import org.junit.Test

class NetworkReportSpreadRegressionTest {
    private fun request(i:Int, t:Long, outcome:RecordedRequest.Outcome)=RecordedRequest(i.toLong(),0,0,t,"tcp","secret-host.invalid",443,123,"secret-app","secret-rule",listOf("secret-node"),10,0,outcome,null)
    private fun query(i:Int, t:Long, transport:String, source:RecordedQuery.Source, outcome:RecordedQuery.Outcome)=RecordedQuery(i.toLong(),0,t,"secret-query.invalid","A",source,"secret-server",transport,listOf("192.0.2.17"),outcome,null)
    private fun spread(values:List<Long>):String {
        if(values.isEmpty())return "p50=unknown p95=unknown"
        val s=values.sorted()
        fun rank(p:Int)=s[((s.size*p+99)/100-1).coerceIn(0,s.lastIndex)]
        return "p50=${rank(50)} p95=${rank(95)}"
    }
    private fun check(requests:List<RecordedRequest>,queries:List<RecordedQuery>) {
        val text=NetworkReport.build("0.8.34","abcdef123456789",36,true,NetworkRecord(true,requests,queries),null,null)
        assertFalse(text.contains("secret-"))
        assertFalse(text.contains("192.0.2.17"))
        val lines=text.lines()
        val allowed=setOf("udp","tcp","dot","doh","doh3","doq","system","dhcp","rcode")
        val expected=queries.filter{it.source==RecordedQuery.Source.UPSTREAM}.groupBy { q->q.transport.lowercase(Locale.ROOT).takeIf{it in allowed}?:"other" }.toSortedMap().map{(k,rows)->"dns_$k count=${rows.size} "+spread(rows.filter{it.outcome!=RecordedQuery.Outcome.FAILED}.map{it.elapsedMs})}
        assertEquals(expected,lines.filter{it.startsWith("dns_")&&!it.startsWith("dns_failures")})
        assertEquals("connect_ms "+spread(requests.filter{it.outcome==RecordedRequest.Outcome.CLOSED&&it.dialMs>0}.map{it.dialMs}),lines.single{it.startsWith("connect_ms ")})
    }
    @Test fun emptySingletonTiesAndRanksAtEveryBoundary() {
        val closed=RecordedRequest.Outcome.CLOSED;val up=RecordedQuery.Source.UPSTREAM;val ok=RecordedQuery.Outcome.ANSWERED
        for(n in listOf(0,1,2,3,7,8,9,16,17,31,32,33,63,64,65,127,128,129,255,256,257,499,500)) {
            check(List(n){i->request(i,if(i%3==0)1000 else (n-i).toLong()+200,closed)},
                List(n){i->query(i,if(i%5==0) -1L else (n-i).toLong()+300,"DoH",up,ok)})
        }
    }
    @Test fun allowlistedOrderFailedRowsOtherTransportAndExtremeSignedTimes() {
        val up=RecordedQuery.Source.UPSTREAM;val cache=RecordedQuery.Source.CACHE
        val ok=RecordedQuery.Outcome.ANSWERED;val failed=RecordedQuery.Outcome.FAILED
        val labels=listOf("TCP","Udp","DoH3","DoH","DoT","DoQ","DhCp","rcode","system","","secret-transport","\u0130","\u212A","OTHER")
        val queryRows=labels.mapIndexed{i,k->query(i,if(i%2==0)Long.MIN_VALUE else Long.MAX_VALUE,k,up,if(i%3==0)failed else ok)}
        val requests=listOf(request(0,Long.MIN_VALUE,RecordedRequest.Outcome.CLOSED),request(1,Long.MAX_VALUE,RecordedRequest.Outcome.CLOSED),request(2,999,RecordedRequest.Outcome.REJECTED),request(3,0,RecordedRequest.Outcome.CLOSED))
        check(requests,queryRows+query(100,42,"secret-cache",cache,ok))
        check(emptyList(),List(500){query(it,it.toLong(),"DoT",up,failed)})
    }
    @Test fun randomizedRecordsPreserveIndependentPercentileAndAllowlistOracle() {
        val r=Random(20207)
        val labels=listOf("udp","tcp","dot","doh","doh3","doq","system","dhcp","rcode","OTHER","secret-transport","\u0130","")
        repeat(1000) {
            fun time()=when(r.nextInt(10)){0->Long.MAX_VALUE;1->Long.MIN_VALUE;else->r.nextLong(-5,3000)}
            val rq=List(r.nextInt(100)){i->request(i,time(),RecordedRequest.Outcome.entries.random(r))}
            val dns=List(r.nextInt(100)){i->query(i,time(),labels.random(r),RecordedQuery.Source.entries.random(r),RecordedQuery.Outcome.entries.random(r))}
            check(rq,dns)
        }
    }
}
