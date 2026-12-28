package io.weave.client.ui

import io.weave.client.domain.Subscription
import io.weave.client.domain.SubscriptionQuota
import io.weave.client.benchmark.B198HostPairs
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Test

private fun priorProjectSubscriptions(
    subscriptions: List<Subscription>, term: String, source: SubscriptionSourceFilter,
    options: PlanOptions = PlanOptions(), now: Long = System.currentTimeMillis(),
    checkActive: () -> Unit,
): SubscriptionProjection {
    val terms = if (term.isEmpty()) null else WeaveSearchTerms(term).takeUnless { it.empty }
    val matches = if (options == PlanOptions() && terms == null && source == SubscriptionSourceFilter.ALL) null else ArrayList<Subscription>()
    var nodes = 0L
    var timed = false
    subscriptions.forEachIndexed { index, row ->
        if (index % 128 == 0) checkActive()
        if ((source == SubscriptionSourceFilter.ALL || row.remote == (source == SubscriptionSourceFilter.REMOTE)) &&
            options.state.matches(row, now) && (terms == null || terms.matchesOne(row.name))) {
            matches?.add(row)
            nodes += row.nodeCount.toLong()
            timed = timed || row.hasTimeLabel()
        }
    }
    checkActive()
    when (options.order) {
        PlanOrder.ORIGINAL -> Unit
        PlanOrder.EXPIRY -> matches?.sortWith(compareBy(nullsLast<Long>()) { it.quota?.expireAtMillis?.takeIf { t -> t > 0 } })
        PlanOrder.REMAINING -> matches?.sortWith(compareBy(nullsLast<Long>()) { it.remainingBytes })
        PlanOrder.UPDATED -> matches?.sortByDescending { it.updatedAtMillis }
        PlanOrder.NODES -> matches?.sortByDescending { it.nodeCount }
    }
    return SubscriptionProjection(matches ?: subscriptions, nodes, timed)
}

class RemainingQuotaOrderB198PerfTest {
    private fun rows(count:Int,seed:Int):List<Subscription>{
        val r=Random(seed)
        return List(count){i ->
            val used=listOf(0L,1L,100L,101L,Long.MAX_VALUE,-1L,r.nextLong(0,1_000_000))[i%7]
            val total=listOf(0L,100L,Long.MAX_VALUE,1L,-1L,r.nextLong(0,1_000_000))[i%6]
            val quota=if(i%17==0)null else SubscriptionQuota(used,total,if(i%3==0)10L else null,i%13==0)
            Subscription("id$i","Plan $i",i%99,quota=quota,updatedAtMillis=if(i%2==0)2L else null,remote=i%2==0,enabled=i%5!=0)
        }.shuffled(r)
    }
    @Test fun actualRemainingComparatorExactPriorAfterQuotaFix() {
        val pairs=B198HostPairs();val now=10L;val options=PlanOptions(order=PlanOrder.REMAINING)
        for(i in 0..200){
            val data=rows(i,i)
            val old=priorProjectSubscriptions(data,"",SubscriptionSourceFilter.ALL,options,now){}
            val next=projectSubscriptions(data,"",SubscriptionSourceFilter.ALL,options,now){}
            assertEquals(old,next)
        }
        for(count in listOf(8,64,512)){
            val data=rows(count,198);val repeats=if(count==512)150 else 1300
            fun run(prior:Boolean):SubscriptionProjection {
                var out=SubscriptionProjection(emptyList(),0,false)
                repeat(repeats){out=if(prior)priorProjectSubscriptions(data,"",SubscriptionSourceFilter.ALL,options,now){}
                    else projectSubscriptions(data,"",SubscriptionSourceFilter.ALL,options,now){}}
                return out
            }
            pairs.run("quota-sort-$count",{run(true)},{run(false)})
        }
    }
}
