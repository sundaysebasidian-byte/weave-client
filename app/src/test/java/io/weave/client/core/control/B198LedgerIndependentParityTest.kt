package io.weave.client.core.control

import java.time.LocalDate
import kotlin.random.Random
import org.junit.Test

class B198LedgerIndependentParityTest {
    @Test fun observesExactV9LedgerAcrossPeriodUidAndCounterBoundaries() {
        var snapshots = 0
        var positiveAlerts = 0
        val dates = listOf(LocalDate.of(2024,2,28),LocalDate.of(2024,2,29),LocalDate.of(2024,3,1),
            LocalDate.of(2024,3,2),LocalDate.of(2024,12,31),LocalDate.of(2025,1,1),
            LocalDate.of(2025,1,2),LocalDate.of(2025,2,1),LocalDate.of(-1,12,31),LocalDate.of(0,1,1))
        for (seed in 0 until 96) {
            val rng = Random(seed)
            val initial = (0 until 8).associate { i ->
                "app$i" to SavedUsage(
                    if (i % 2 == 0) LimitPeriod.DAY.key(dates[0]) else LimitPeriod.MONTH.key(dates[0]),
                    if (i == 7) Long.MAX_VALUE else (i * 15L), listOf(0,80,100)[i%3])
            }
            val a = PriorB198AppControlLedger(initial)
            val b = AppControlLedger(initial)
            for ((step,today) in dates.withIndex()) {
                val shape = (0 until 80).map { i ->
                    AppControl("app$i", offScreen = rng.nextBoolean(), metered = rng.nextBoolean(),
                        background = rng.nextBoolean(), limitBytes = when ((i+step+seed)%6) {
                            0 -> 0L; 1 -> 1L; 2 -> 100L; 3 -> AppControl.MAX_LIMIT; else -> 10_000L
                        }, period = if ((i+seed)%2==0) LimitPeriod.DAY else LimitPeriod.MONTH,
                        stopAtLimit = rng.nextBoolean(), damaged = rng.nextBoolean())
                }
                val apps = shape.filterIndexed { i,_ -> (i + step) % 7 != 0 }
                    .associateWith { row -> (row.packageName.removePrefix("app").toInt() + step/3)%19 + 1000 }
                val listed = if (step%3==0) shape + shape.take(4) else shape
                val counts = (1000 until 1019).filter { (it+step)%5 != 0 }.associateWith { uid ->
                    when ((uid+step+seed)%7) {
                        0 -> -1L; 1 -> 0L; 2 -> Long.MAX_VALUE; 3 -> 25L; else -> uid.toLong()*100L+step*1000L
                    }
                }
                val oldAlerts=a.observe(apps,counts,today,listed)
                val newAlerts=b.observe(apps,counts,today,listed)
                check(oldAlerts==newAlerts)
                positiveAlerts+=newAlerts.size
                check(a.saved()==b.saved() && a.ready(apps)==b.ready(apps))
                check(shape.all{ a.used(it.packageName)==b.used(it.packageName) })
                val state=DeviceState(rng.nextBoolean(),rng.nextBoolean(),setOf(1001,1008,1015))
                check(a.policy(apps,state)==b.policy(apps,state))
                snapshots++
            }
        }
        // Explicit no-limited-app and absent-list retirement controls.
        val a=PriorB198AppControlLedger(mapOf("gone" to SavedUsage("2024-01",90L,80)))
        val b=AppControlLedger(mapOf("gone" to SavedUsage("2024-01",90L,80)))
        check(a.observe(emptyMap(),emptyMap(),dates[0],emptyList())==b.observe(emptyMap(),emptyMap(),dates[0],emptyList()))
        check(a.saved()==b.saved() && b.saved().isEmpty())
        check(snapshots==960 && positiveAlerts>0)
        println("B198-OBSERVE-PARITY snapshots=$snapshots positiveAlerts=$positiveAlerts retirement=1")
    }

    @Test fun encodesIdenticalOrderedBytesIncludingExtrema() {
        var cases=0
        val limits=longArrayOf(Long.MIN_VALUE,Long.MIN_VALUE+1,-1,0,1,Long.MAX_VALUE-1,Long.MAX_VALUE)
        val uid=intArrayOf(Int.MIN_VALUE,-1,0,1,Int.MAX_VALUE)
        for(seed in 0 until 64){
            val rng=Random(seed)
            for(n in listOf(0,1,2,8,128,1024)){
                val rows=List(n){i ->
                    CoreAppPolicy(uid[(seed+i)%uid.size],rng.nextBoolean(),rng.nextBoolean(),
                        limits[(i+2*seed)%limits.size],limits[(3*i+seed)%limits.size])
                }
                for(watch in listOf(false,true)){
                    val epoch=limits[(seed+n)%limits.size]
                    check(PriorB198AppControlLedger.encode(rows,watch,epoch)==AppControlLedger.encode(rows,watch,epoch))
                    cases++
                }
            }
        }
        check(AppControlLedger.encode(emptyList(),false,Long.MIN_VALUE)==
            "{\"apps\":[],\"watch\":false,\"watchEpoch\":-9223372036854775808}")
        check(AppControlLedger.encode(listOf(CoreAppPolicy(-1,true,false,-2L,3L)),true,4L)==
            "{\"apps\":[{\"uid\":-1,\"block\":true,\"meter\":false,\"offset\":-2,\"limit\":3}],\"watch\":true,\"watchEpoch\":4}")
        check(cases==768)
        println("B198-ENCODE-PARITY cases=$cases direct=2")
    }
}
