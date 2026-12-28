package io.weave.client.core.diagnostics

import io.weave.client.benchmark.B198HostPairs
import java.util.UUID
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Test

private fun priorRetain(history: TrafficHistory, today: Long): TrafficHistory {
        val consent = history.consent ?: return TrafficHistory(null)
        if (consent.keepDays !in TrafficHistoryCodec.periods) return TrafficHistory(null)
        var nodeRows = 0
        return history.copy(days = history.days.asSequence().filter {
            it.epochDay in (today - consent.keepDays + 1)..today && it.key.valid() &&
                it.count.up >= 0 && it.count.down >= 0 && it.count.appearances >= 0
        }.distinctBy { it.epochDay to it.key }.sortedByDescending { it.epochDay }
            .filter { it.key.axis != EvidenceAxis.NODE || (consent.nodes && ++nodeRows <= 3600) }.toList())
    }

class TrafficHistoryRetainB198PerfTest {
    private val keys=List(192){i->TrafficKey(EvidenceAxis.NODE,UUID.nameUUIDFromBytes("node-$i".toByteArray()).toString())}
    private val route=TrafficKey(EvidenceAxis.ROUTE,EvidenceRoute.DIRECT.name)
    private val rule=TrafficKey(EvidenceAxis.RULE,EvidenceRule.DOMAIN.name)
    private val invalid=TrafficKey(EvidenceAxis.NODE,"invalid-fixture")
    private val token=UUID(1,2)
    private fun history(today:Long,days:Int,dense:Boolean,nodes:Boolean):TrafficHistory {
        val rows=buildList {
            for(d in 0..days) {
                val day=today-d
                add(TrafficDay(day,route,TrafficCount(1,2,1)));add(TrafficDay(day,rule,TrafficCount(3,4,1)))
                if(dense)for(key in keys) {
                    add(TrafficDay(day,key,TrafficCount(12,34,1)))
                    add(TrafficDay(day,key,TrafficCount(99,99,2)))
                }
                add(TrafficDay(day,invalid,TrafficCount(9,9,9)))
                add(TrafficDay(day,route,TrafficCount(-1,1,0)))
            }
        }
        return TrafficHistory(TrafficConsent(token,days,nodes),rows)
    }
    @Test fun actualPriorAndCurrentRetainForEveryConsentAndBoundedHistory() {
        val pairs=B198HostPairs()
        val rng=Random(198)
        repeat(201){i->
            val today=if(i%25==0)Long.MIN_VALUE else if(i%27==0)Long.MAX_VALUE else 20000L
            val h=history(today,listOf(1,7,30)[i%3],i%2==0,i%3==0)
            val candidate=h.copy(days=h.days.shuffled(rng))
            assertEquals(priorRetain(candidate,today),TrafficHistoryCodec.retain(candidate,today))
            assertEquals(priorRetain(h.copy(consent=null),today),TrafficHistoryCodec.retain(h.copy(consent=null),today))
        }
        for((days,dense,nodes) in listOf(Triple(1,false,false),Triple(7,true,true),Triple(30,true,true),Triple(30,true,false))){
            val today=20000L;val h=history(today,days,dense,nodes);val repeats=if(dense)30 else 800
            fun run(prior:Boolean):TrafficHistory {var out=h;repeat(repeats){out=if(prior)priorRetain(h,today) else TrafficHistoryCodec.retain(h,today)};return out}
            pairs.run("history-$days-$dense-$nodes",{run(true)},{run(false)})
        }
    }
}
